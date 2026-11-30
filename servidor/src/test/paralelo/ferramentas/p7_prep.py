#!/usr/bin/env python3
"""Hoshiestar - passo 7: prepara o mundo base com varias regioes elegiveis (ver p7_sites.py).

  p7_prep.py gerar      boot 1: mundo plano novo, bots nos 8 sitios (chunks gerados), save-all, stop -> p7/mundo-gerado
  p7_prep.py varrer     (sem servidor) lista os tiles que nao sao da montagem nos chunks dos sitios -> p7/remover.txt
  p7_prep.py construir  boot 2: restaura mundo-gerado, modo sombra, tira os tiles estranhos (setblock ar), monta as 32
                        mini-bases, confere bloco a bloco, le 'estado' e 'motivos' ate haver 7 regioes elegiveis (ou
                        parar de melhorar), save-all, stop -> p7/mundo-base
  p7_prep.py ajustar    (7b) boot: restaura P7_BASE (padrao p7/mundo-base), tira com setblock os tiles que NAO sao da montagem
                        nas janelas dos sitios dados em --sitios (padrao: todos), CONFERINDO a resposta de cada setblock (chunk
                        nao carregado: leva o bot ate la e repete), regrava e varre o mundo salvo (save-all) ate nao sobrar
                        tile estranho (ate 3 passadas), le 'estado'/'motivos', confere por p7_lotes.py, save-all, stop ->
                        P7_OUT (padrao SAIDA/mundo-base-7b). A base nunca e alterada.

Saidas em P7_SAIDA (padrao p7/). Nunca usa kill; para com 'stop'. Nao imprime config da copia.

Posicao dos bots e janela da varredura: p7_sites.bot_pos() / janela_bot() (um lugar so; igual a dos boots do p7_boot.py).
Varredura = chunks a (distancia de visao + 2) do chunk do BOT (o tile e o 3x3 do G1 dele). Distancia de visao fixada
(p7lib.fixar_visao) no spigot.yml e no server.properties e conferida ao subir."""
import argparse
import os
import re
import shutil
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import p7lib as L  # noqa: E402
import b_monta_paralelo as monta  # noqa: E402
import p7_janela as J  # noqa: E402
import p7_lotes as LOTES  # noqa: E402
r = L.r
sites = L.sites
P = L.P
SAIDA = L.SAIDA
COPIA = L.COPIA
TOOLS = os.environ.get("HOSHIE_TOOLS", "/home/user/Hoshiestar/tools")
sys.path.insert(0, TOOLS)
ESPERADAS = 7
VIEW = L.VIEW
MARGEM = 2          # a varredura vai ate (distancia de visao + 2) chunks do chunk do bot: o tile e o 3x3 do G1 dele
MAX_PASSADAS = 3    # passadas de "varrer o mundo salvo e remover o que sobrou" dentro de um boot
RESP = {"Block placed": "ok", "Cannot place block outside of the world": "fora", "The block couldn't be placed": "igual"}
RE_RESP = re.compile(r"MinecraftServer\]: (Block placed|Cannot place block outside of the world|The block couldn't be placed)")


def libs():
    dst = COPIA + "/libraries"
    if not os.path.isdir(dst):
        shutil.copytree(L.S + "/degrauB/p6c/boot/copia/libraries", dst, symlinks=True)
        r.log("libraries copiadas de p6c/boot/copia (so leitura na origem)")


def mundo_plano():
    p = COPIA + "/server.properties"
    s = open(p).read()
    for k, v in (("level-type", "FLAT"), ("generator-settings", "2;7,2x3,2;1;"), ("spawn-monsters", "false"),
                 ("spawn-animals", "false"), ("spawn-npcs", "false"), ("allow-flight", "true")):
        if re.search(r"(?m)^%s=" % re.escape(k), s):
            s = re.sub(r"(?m)^%s=.*$" % re.escape(k), "%s=%s" % (k, v), s)
        else:
            s += "%s=%s\n" % (k, v)
    open(p, "w").write(s)


# ---------------------------------------------------------------- varredura (offline) e remocao (com conferencia)

def escolher_sitios(csv):
    por = {s[0]: s for s in sites.SITIOS}
    if not csv:
        return list(sites.SITIOS)
    out = []
    for n in [x.strip() for x in csv.split(",") if x.strip()]:
        if n not in por:
            sys.exit("ERRO: sitio desconhecido '%s' (valem: %s)" % (n, ", ".join(por)))
        out.append(por[n])
    return out


def ler_extras(texto):
    """'x,z;x,z' -> [(x, z)]: posicoes onde um bot vai ser levado (ex.: ate um bau) e cuja janela tambem tem de ficar limpa."""
    out = []
    for c in [x for x in (texto or "").split(";") if x.strip()]:
        x, z = c.split(",")
        out.append((int(x), int(z)))
    return out


def chunks_varridos(sitios, extras=()):
    """{(cx, cz): nome do sitio} que a varredura cobre: (VIEW + MARGEM) chunks em volta do chunk do BOT de cada sitio
    (p7_sites.janela_bot) e em volta de cada posicao extra."""
    dono = {}
    for s in sitios:
        for c in sites.janela_bot(s, VIEW + MARGEM):
            dono.setdefault(c, s[0])
    for x, z in extras:
        for dx in range(-VIEW - MARGEM, VIEW + MARGEM + 1):
            for dz in range(-VIEW - MARGEM, VIEW + MARGEM + 1):
                dono.setdefault(((x >> 4) + dx, (z >> 4) + dz), "extra")
    return dono


def varrer_mundo(mundo, sitios, extras=(), aceitar=()):
    """Tiles que NAO sao da montagem nas janelas varridas (inclui a camada funda do AkashicBellow, y < 0): [(sitio, id, (x,y,z))].
    `aceitar`: trechos de id que ficam de fora da lista (excecao EXPLICITA, impressa por quem chama; ex.: a fenda do
    DimDoors volta sozinha depois do setblock)."""
    import mundo_nbt as N
    pos = sites.posicoes()
    dono = chunks_varridos(sitios, extras)
    achados, vistos = [], set()
    for cx, cz, lv in N.todos_os_chunks(mundo, 0, lambda a, b: (a, b) in dono):
        for chave in ("TileEntities", "AkashicBellowDeepTiles"):
            for t in lv.get(chave, []) or []:
                tid = str(t.get("id"))
                p = (t.get("x"), t.get("y"), t.get("z"))
                if p in pos or p in vistos:
                    continue
                if chave == "AkashicBellowDeepTiles":
                    if "lichen" in tid:
                        continue
                    tid = "fundo:" + tid
                if any(a and a in tid for a in aceitar):
                    continue
                vistos.add(p)
                achados.append((dono[(cx, cz)], tid, p))
    return achados


def comandos_de_remocao(achados):
    cmds = []
    for nome, tid, p in achados:
        if "Rift" in tid:
            cmds.append("setblock %d %d %d minecraft:stone 0 replace" % p)
        cmds.append("setblock %d %d %d minecraft:air 0 replace" % p)
    return cmds


def resumo(achados):
    por = {}
    for nome, tid, p in achados:
        por[(nome, tid)] = por.get((nome, tid), 0) + 1
    return ["%s %s: %d" % (k[0], k[1], v) for k, v in sorted(por.items())]


def esperar_marca(desde, marca, limite=300):
    return r.esperar_texto(COPIA + "/console.log", marca, desde=desde, limite=limite, passo=2)


def _lote(parte):
    """Manda `parte` (setblock) + um 'say marca' e le UMA resposta por comando: 'ok' | 'igual' | 'fora' (chunk nao
    carregado). None se faltou marca ou o numero de respostas nao bateu (quem chama repete um por um)."""
    cl = COPIA + "/console.log"
    marca = "p7-sb-%d" % int(time.time() * 1000)
    n = r.tamanho(cl)
    monta.enviar(COPIA, parte + ["say " + marca], lote=len(parte) + 1, pausa=0.0)
    if not esperar_marca(n, marca, 120):
        return None
    txt = L.lido_desde(cl, n)
    txt = txt[:txt.index(marca)]
    resp = RE_RESP.findall(txt)
    if len(resp) != len(parte):
        return None
    return [RESP[x] for x in resp]


def aplicar_setblocks(cmds, lote=20):
    """[(comando, 'ok'|'igual'|'fora'|'?')]. Em lotes; se o numero de respostas de um lote nao bate, repete esse lote um por um."""
    out = []
    for i in range(0, len(cmds), lote):
        parte = cmds[i:i + lote]
        res = _lote(parte)
        if res is None:
            res = []
            for c in parte:
                x = _lote([c])
                res.append(x[0] if x else "?")
        out.extend(zip(parte, res))
    return out


def visitar(x, z, espera):
    """Leva o bot do sitio mais perto ate (x, z) para o chunk carregar e espera."""
    nome = min(sites.bot_posicoes(), key=lambda b: (b[1] - x) ** 2 + (b[2] - z) ** 2)[0]
    r.cmd(COPIA, "tp %s %d 6 %d" % (nome, x, z))
    time.sleep(espera)


def remover_verificado(cmds):
    """Aplica os setblock e CONFERE a resposta de cada um. Resposta 'fora' (chunk nao carregado) -> leva o bot ate o
    chunk, espera e repete (ate 3 tentativas, esperas crescentes). Devolve a lista dos comandos que NAO foram aplicados."""
    pend = list(cmds)
    for tent in range(1, 4):
        res = aplicar_setblocks(pend)
        falhas = [c for c, st in res if st in ("fora", "?")]
        r.log("remocao, tentativa %d: %d comando(s); aplicados %d, ja iguais %d, fora do mundo ou sem resposta %d" % (
            tent, len(res), sum(1 for _, s in res if s == "ok"), sum(1 for _, s in res if s == "igual"), len(falhas)))
        if not falhas:
            return []
        grupos = {}
        for c in falhas:
            p = c.split()
            grupos.setdefault((int(p[1]) >> 4, int(p[3]) >> 4), []).append(c)
        pend = []
        aplicados = 0
        for (cx, cz), cs in sorted(grupos.items()):
            visitar(cx * 16 + 8, cz * 16 + 8, 6 * tent)
            res2 = aplicar_setblocks(cs)
            aplicados += sum(1 for _, st in res2 if st in ("ok", "igual"))
            pend += [c for c, st in res2 if st in ("fora", "?")]
        r.log("  depois de levar o bot a %d chunk(s): aplicados %d, ainda fora %d" % (len(grupos), aplicados, len(pend)))
        if not pend:
            return []
    r.log("ERRO: %d remocao(oes) NAO aplicada(s) depois de 3 tentativas (chunk nunca carregou ou o jogo nao respondeu): %s" % (
        len(pend), pend[:5]))
    return pend


def salvar_e_esperar():
    cl = COPIA + "/console.log"
    n = r.tamanho(cl)
    r.cmd(COPIA, "save-all")
    return r.esperar_texto(cl, "Save complete", desde=n, limite=180, passo=2)


def limpar_ate_nao_sobrar(sitios, bots, extras=(), aceitar=()):
    """Varre o MUNDO SALVO da copia (save-all antes) nas janelas dos bots e remove (com conferencia da resposta) o que nao e
    da montagem; repete ate nao sobrar nada ou ate MAX_PASSADAS. Chunks recem-carregados podem ganhar masmorra funda do
    AkashicBellow, por isso a varredura e refeita depois de cada remocao. Devolve (sobras, nao_aplicados)."""
    nao = []
    achados = []
    for passada in range(1, MAX_PASSADAS + 2):
        salvar_e_esperar()
        achados = varrer_mundo(COPIA + "/" + r.MUNDO, sitios, extras, aceitar)
        r.log("varredura %d (mundo salvo da copia, janelas dos bots + %d extra(s)): %d tile(s) estranho(s) %s" % (
            passada, len(extras), len(achados), resumo(achados)[:12]))
        if not achados or passada > MAX_PASSADAS:
            break
        nao = remover_verificado(comandos_de_remocao(achados))
        bots.teleportar()      # volta cada bot ao seu lugar (a janela de teste e a de p7_sites.bot_pos)
        time.sleep(20)
        if nao:
            break
    return achados, nao


def extras_com_regiao(extras):
    """[(x, z)] -> [(x, z, letra da regiao do sitio mais perto)] para a simulacao incluir a janela do bot teleportado."""
    out = []
    for x, z in extras:
        nome = min(sites.bot_posicoes(), key=lambda b: (b[1] - x) ** 2 + (b[2] - z) ** 2)[0]
        out.append((x, z, sites.REGIAO_DO_SITIO[nome]))
    return out


def crescem_na_caixa(m1, m2, caixas, regiao):
    """Quantas linhas do `motivos` ainda CRESCEM entre as leituras m1 e m2 com o ULTIMO exemplo (so um por texto) dentro da caixa do
    `hoshie regioes` que contem o bot da regiao (letra). 0 = nenhum motivo conhecido derruba essa regiao agora."""
    bots_g = [(x, z) for _, reg, x, z in J.bots_padrao() if reg == regiao]
    cx = [c for c in caixas if any(c["x0"] <= x <= c["x1"] and c["z0"] <= z <= c["z1"] for x, z in bots_g)]
    n = 0
    for txt_m, (c2, ex) in m2.items():
        if c2 > m1.get(txt_m, (0, None))[0] and any(c["x0"] <= ex[0] <= c["x1"] and c["z0"] <= ex[2] <= c["z1"] for c in cx):
            n += 1
    return n


def exemplos_g3(texto, sitios, extras=()):
    """Posicoes de exemplo das linhas G3 do `motivos` que caem DENTRO das janelas varridas e fora da montagem."""
    dono = chunks_varridos(sitios, extras)
    pos = sites.posicoes()
    out = []
    for m in re.finditer(r"G3: [^\n]*?\(ex\.: (-?\d+), (-?\d+), (-?\d+)\)", texto):
        p = tuple(int(m.group(k)) for k in (1, 2, 3))
        if p not in pos and ((p[0] >> 4), (p[2] >> 4)) in dono and p not in out:
            out.append(p)
    return out


def ler_motivos(txt):
    """Linhas do `hoshie paralelo motivos` -> {texto: (contagem desde o boot, exemplo)}."""
    out = {}
    for m in re.finditer(r"(\d+)x\s+((?:G\d|portao da dimensao): [^\n]*?)\s+\(ex\.: (-?\d+), (-?\d+), (-?\d+)\)", txt):
        out[m.group(2).strip()] = (int(m.group(1)), tuple(int(m.group(k)) for k in (3, 4, 5)))
    return out


def motivos_agora(n_linhas=30):
    cl = COPIA + "/console.log"
    n = r.tamanho(cl)
    r.cmd(COPIA, "hoshie paralelo motivos %d" % n_linhas)
    time.sleep(6)
    return ler_motivos(L.lido_desde(cl, n))


def varrer():
    """(sem servidor) lista os tiles estranhos nas janelas dos bots do mundo P7_BASE e grava SAIDA/remover.txt."""
    mundo = os.environ.get("P7_BASE", P + "/mundo-gerado")
    sitios = escolher_sitios(os.environ.get("P7_SITIOS"))
    estranhos = varrer_mundo(mundo, sitios, ler_extras(os.environ.get("P7_EXTRAS")), tuple(filter(None, os.environ.get("P7_ACEITAR", "").split(","))))
    with open(SAIDA + "/remover.txt", "w") as f:
        for c in comandos_de_remocao(estranhos):
            f.write(c + "\n")
    print("tiles estranhos nas janelas dos bots (VIEW %d + %d): %d" % (VIEW, MARGEM, len(estranhos)))
    for l in resumo(estranhos):
        print("   " + l)
    return 0


# ---------------------------------------------------------------- boots

def gerar():
    libs()
    if not os.path.isdir(COPIA + "/" + r.MUNDO):
        mundo_plano()
    base = os.environ.get("P7_BASE")
    if not base:
        base = P + "/mundo-vazio"
        if os.path.isdir(base):
            shutil.rmtree(base)
        os.makedirs(base)
    r.restaurar(COPIA, base)
    open(COPIA + "/hoshiestar.yml", "w").write(L.yml(paralelo=False))
    L.fixar_visao(COPIA, VIEW + 1)      # um chunk a mais para gerar tambem a margem do G1
    r.ligar(L.A, COPIA, [])
    t0 = time.time()
    if not L.conferir_visao_arquivo(COPIA, VIEW + 1):
        r.cmd(COPIA, "stop")
        sys.exit("ERRO: a distancia de visao da copia nao e a fixada")
    time.sleep(20)
    r.regras(COPIA)
    b = L.Bots(COPIA, SAIDA, sites.bot_posicoes())
    b.entrar(t0, 30)
    b.teleportar()
    r.log("esperando 150 s para gerar os chunks em volta de cada bot")
    time.sleep(150)
    cl = COPIA + "/console.log"
    n = r.tamanho(cl)
    r.cmd(COPIA, "save-all")
    r.esperar_texto(cl, "Save complete", desde=n, limite=180, passo=2)
    b.sair()
    time.sleep(3)
    ok = r.parar(COPIA, dumps_em=SAIDA)
    r.guardar(COPIA, os.environ.get("P7_OUT", SAIDA + "/mundo-gerado"))
    shutil.copyfile(cl, SAIDA + "/gerar-console.log")
    r.log("mundo gerado guardado; parada limpa: %s" % ok)
    return 0 if ok else 1


def subir_com_bots():
    """Liga a copia na base que preparar_copia restaurou, confere a distancia de visao (arquivo e jogo), poe os 8 bots nos
    lugares de p7_sites.bot_pos. Devolve (t0, bots) ou sai com erro."""
    r.ligar(L.A, COPIA, [])
    t0 = time.time()
    ok_arq = L.conferir_visao_arquivo(COPIA, VIEW)     # depois do 'Done': o servidor pode ter reescrito o spigot.yml
    if not ok_arq:
        r.cmd(COPIA, "stop")
        sys.exit("ERRO: a distancia de visao da copia nao e a fixada (arquivos)")
    time.sleep(20)
    r.regras(COPIA)
    b = L.Bots(COPIA, SAIDA, sites.bot_posicoes())
    if not b.entrar(t0, 30):
        r.log("ERRO: nem todos os bots entraram")
    if not b.teleportar():
        r.log("ERRO: nem todos os bots chegaram ao lugar (x e z conferidos)")
    time.sleep(45)
    if not L.conferir_visao_jogo(COPIA, VIEW):
        r.log("ERRO: o jogo nao mostra a distancia de visao fixada (veja 'visao fixada (jogo)')")
        b.sair()
        time.sleep(3)
        r.parar(COPIA, dumps_em=SAIDA)
        sys.exit(2)
    return t0, b


def construir():
    libs()
    sitios = list(sites.SITIOS)
    aceitar = tuple(filter(None, os.environ.get("P7_ACEITAR", "").split(",")))
    L.preparar_copia(os.environ.get("P7_BASE", P + "/mundo-gerado"), L.yml(modo="sombra", aquecimento=100, sinal=200), view=VIEW)
    t0, b = subir_com_bots()
    cl = COPIA + "/console.log"
    # 1) tiles estranhos: varre o mundo salvo da copia, remove (resposta de cada setblock conferida), varre de novo
    r.log("excecao explicita (tiles que ficam): %s" % (list(aceitar) or "nenhuma"))
    sobras, nao = limpar_ate_nao_sobrar(sitios, b, (), aceitar)
    falhou = bool(nao or sobras)
    if falhou:
        r.log("ERRO: limpeza incompleta: %d remocao(oes) nao aplicadas, %d tile(s) estranho(s) sobraram %s" % (len(nao), len(sobras), resumo(sobras)[:12]))
    # 2) montagem
    m = sites.montagem()
    n = r.tamanho(cl)
    monta.enviar(COPIA, m.cmds + ["say p7-monta-fim"])
    if not esperar_marca(n, "p7-monta-fim", 600):
        r.log("ERRO: montagem sem resposta")
        return 1
    n = r.tamanho(cl)
    monta.enviar(COPIA, ["testforblock %d %d %d %s" % c for c in m.conferir] + ["say p7-confere-fim"], lote=60, pausa=0.5)
    esperar_marca(n, "p7-confere-fim", 600)
    txt = L.lido_desde(cl, n)
    ok = txt.count("Successfully found the block")
    fora = txt.count("outside of the world")
    r.log("conferencia: %d de %d blocos achados; 'outside of the world': %d" % (ok, len(m.conferir), fora))
    # 3) elegibilidade
    melhor = 0
    for rodada in range(8):
        time.sleep(30)
        t, d = L.estado(COPIA)
        L.mostrar(t, ("ultimo tick",))
        n = r.tamanho(cl)
        r.cmd(COPIA, "hoshie paralelo motivos 20")
        time.sleep(5)
        mot = L.lido_desde(cl, n)
        for l in mot.splitlines():
            if "motivo" in l.lower() or "regiao" in l.lower() or "exemplo" in l.lower() or "  " in l:
                print("    " + re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l)[:300], flush=True)
        eleg = d.get("elegiveis", 0)
        r.log("rodada %d: regioes elegiveis %s de %s com tile" % (rodada, eleg, d.get("com_tile")))
        melhor = max(melhor, eleg)
        if eleg >= ESPERADAS:
            break
        # tiles de exemplo das linhas G3 que caem nas janelas dos bots (a do spawn, (0,0,0) e as de fora ficam de fora)
        cs = comandos_de_remocao([("exemplo", "G3", p) for p in exemplos_g3(mot, sitios)])
        if not cs:
            break
        r.log("tiles de exemplo dos motivos dentro das janelas (removidos agora, resposta conferida): %d" % len(cs))
        if remover_verificado(cs):
            falhou = True
            break
        b.teleportar()
    salvar_e_esperar()
    b.sair()
    time.sleep(3)
    okp = r.parar(COPIA, dumps_em=SAIDA)
    r.guardar(COPIA, SAIDA + "/mundo-base")
    shutil.copyfile(cl, SAIDA + "/construir-console.log")
    r.log("mundo-base guardado; melhor numero de regioes elegiveis: %d (esperado %d); parada limpa: %s" % (melhor, ESPERADAS, okp))
    return 0 if okp and melhor >= ESPERADAS and not falhou else 2


def ajustar(argv):
    ap = argparse.ArgumentParser(prog="p7_prep.py ajustar")
    ap.add_argument("--sitios", help="nomes separados por virgula (ex.: ParE1,ParE2); padrao: todos")
    ap.add_argument("--extras", help="x,z;x,z posicoes para onde um bot sera levado depois (ex.: junto de um bau); a janela delas tambem e limpa")
    ap.add_argument("--aceitar", default="", help="ids (trechos) que ficam, de proposito; a fenda do DimDoors volta sozinha")
    ap.add_argument("--exigir", default="", help="regioes (letras, virgula) que TEM de ficar elegiveis no fim (ex.: E)")
    ap.add_argument("--rotulo", default="ajustar")
    a = ap.parse_args(argv)
    sitios = escolher_sitios(a.sitios)
    extras = ler_extras(a.extras)
    aceitar = tuple(x for x in a.aceitar.split(",") if x)
    exigir = [x for x in a.exigir.split(",") if x]
    base = os.environ.get("P7_BASE", P + "/mundo-base")
    saida = os.environ.get("P7_OUT", SAIDA + "/mundo-base-7b")
    if os.path.abspath(saida) == os.path.abspath(base):
        sys.exit("ERRO: P7_OUT e a propria base: a base nunca e alterada")
    r.log("ajustar: base %s -> saida %s; sitios %s; extras %s; excecao explicita (tiles que ficam): %s; exigir elegivel: %s" % (
        os.path.basename(base), saida, [s[0] for s in sitios], extras, list(aceitar) or "nenhuma", exigir or "-"))
    antes = J.simular(base, VIEW, J.bots_padrao(), J.TICAM_P7)
    el0, soma0 = J.eleg_e_tiles(antes)
    r.log("simulacao ANTES (base, R=%d): elegiveis %s, %d tiles na fase" % (VIEW, el0, soma0))
    libs()
    L.preparar_copia(base, L.yml(modo="sombra", aquecimento=100, sinal=200), view=VIEW)
    t0, b = subir_com_bots()
    cl = COPIA + "/console.log"
    t, d_antes = L.estado(COPIA)
    r.log("estado ANTES da limpeza: elegiveis %s de %s com tile; tiles na fase %s" % (d_antes.get("elegiveis"), d_antes.get("com_tile"), d_antes.get("tiles_fase")))
    sobras, nao = limpar_ate_nao_sobrar(sitios, b, extras, aceitar)
    time.sleep(40)
    # `motivos` soma desde o boot e guarda um exemplo: so mostra que um motivo ACABOU se a contagem para de crescer. Duas
    # leituras com 45 s de intervalo, depois da limpeza e de os bots voltarem aos lugares:
    m1 = motivos_agora()
    time.sleep(45)
    m2 = motivos_agora()
    t, d_depois = L.estado(COPIA)
    r.log("motivos (contagem desde o boot; 'cresce' = ainda derruba alguma regiao agora; exemplo = o ultimo):")
    for txt_m in sorted(set(m1) | set(m2), key=lambda k: -m2.get(k, (0,))[0]):
        c1, c2 = m1.get(txt_m, (0, None))[0], m2.get(txt_m, (0, None))[0]
        ex = m2.get(txt_m, m1.get(txt_m, (0, None)))[1]
        print("    %-95s %7d -> %7d  %s ex. %s" % (txt_m[:95], c1, c2, "CRESCE" if c2 > c1 else "parou  ", ex), flush=True)
    n = r.tamanho(cl)
    r.cmd(COPIA, "hoshie regioes")
    time.sleep(6)
    caixas = []
    for l in L.lido_desde(cl, n).splitlines():
        if " dim 0 " in l:
            print("    " + re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l)[:200], flush=True)
            mm = LOTES.RE_REGIAO.search(l.rstrip())
            if mm:
                caixas.append(dict(x0=int(mm.group(2)), x1=int(mm.group(3)), z0=int(mm.group(4)), z1=int(mm.group(5))))
    cresce_na_caixa = {g: crescem_na_caixa(m1, m2, caixas, g) for g in exigir}
    r.log("estado DEPOIS da limpeza: elegiveis %s de %s com tile; tiles na fase %s" % (d_depois.get("elegiveis"), d_depois.get("com_tile"), d_depois.get("tiles_fase")))
    salvar_e_esperar()
    b.sair()
    time.sleep(3)
    okp = r.parar(COPIA, dumps_em=SAIDA)
    r.guardar(COPIA, saida)
    console = SAIDA + "/%s-console.log" % a.rotulo
    shutil.copyfile(cl, console)
    # conferencias finais, OFFLINE, no mundo que ficou guardado
    rc = 0
    final = varrer_mundo(saida, sitios, extras, aceitar)
    r.log("varredura FINAL do mundo guardado: %d tile(s) estranho(s) nas janelas %s" % (len(final), resumo(final)[:12]))
    if nao or final:
        rc = 2
        r.log("ERRO: %d remocao(oes) nao aplicadas; %d tile(s) estranho(s) restam no mundo guardado" % (len(nao), len(final)))
    ex_reg = extras_com_regiao(extras)
    res = J.simular(saida, VIEW, J.bots_padrao(), J.TICAM_P7, extras=ex_reg)
    el1, soma1 = J.eleg_e_tiles(res)
    r.log("simulacao DEPOIS (mundo guardado, R=%d%s): elegiveis %s, %d tiles na fase" % (VIEW, " + janelas extras" if ex_reg else "", el1, soma1))
    # robustez: com a janela um chunk maior (e a base antes) a regiao exigida continua elegivel?
    antes_mais = J.simular(base, VIEW + 1, J.bots_padrao(), J.TICAM_P7, extras=ex_reg)
    res_mais = J.simular(saida, VIEW + 1, J.bots_padrao(), J.TICAM_P7, extras=ex_reg)
    r.log("simulacao com R=%d: base antes: elegiveis %s; mundo guardado: elegiveis %s" % (
        VIEW + 1, J.eleg_e_tiles(antes_mais)[0], J.eleg_e_tiles(res_mais)[0]))
    for g in exigir:
        for rotulo, rr in (("R=%d" % VIEW, res), ("R=%d" % (VIEW + 1), res_mais)):
            if not rr[g]["elegivel"]:
                rc = 2
                r.log("ERRO: a regiao %s NAO ficou elegivel na simulacao com %s (bloqueadores %s; G1 %d)" % (
                    g, rotulo, rr[g]["bloqueadores"], len(rr[g]["g1"])))
    for g in el0:
        if g not in el1:
            rc = 2
            r.log("ERRO: regressao: a regiao %s era elegivel antes e nao e mais" % g)
    saida_txt = []
    inf = LOTES.analisar(console, saida, VIEW, J.TICAM_P7, saida=lambda s: (saida_txt.append(s), print("    " + s, flush=True)))
    if not inf.get("ok"):
        rc = 2
        r.log("ERRO: o console nao confere com a simulacao (veja acima)")
    elif exigir and not all(g in inf["elegiveis_sim"] for g in exigir):
        rc = 2
    ndepois = d_depois.get("elegiveis")
    r.log("RESUMO (inferencia): elegiveis antes %s, depois %s; regioes elegiveis pela simulacao+console: %s; linhas do motivos que ainda crescem com o ultimo exemplo dentro da caixa de cada regiao exigida: %s; parada limpa: %s; rc %d" % (
        d_antes.get("elegiveis"), ndepois, el1, cresce_na_caixa or "-", okp, rc))
    for g, n_dentro in cresce_na_caixa.items():
        if n_dentro:
            rc = 2
            r.log("ERRO: %d linha(s) do motivos ainda crescem com exemplo dentro da caixa da regiao %s" % (n_dentro, g))
    return rc if okp else max(rc, 1)


if __name__ == "__main__":
    if len(sys.argv) < 2 or sys.argv[1] not in ("gerar", "varrer", "construir", "ajustar"):
        sys.exit(__doc__)
    if sys.argv[1] == "ajustar":
        sys.exit(ajustar(sys.argv[2:]))
    sys.exit({"gerar": gerar, "varrer": varrer, "construir": construir}[sys.argv[1]]())
