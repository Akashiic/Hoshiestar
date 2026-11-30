#!/usr/bin/env python3
"""7b (testador, trazido para o fork): boot principal (casos A, B, C, D) e boot de religar. Copia de teste (127.0.0.1, offline). Nunca imprime
config. Uso: p7b_main.py main|religar --base <mundo> --saida <mundo-saida> [--rotulo R] [--threads 3] [--saida-geral <pasta>]
(P7_COPIA escolhe a copia de teste; HOSHIE_JAR o jar.)
main:    modo paralelo (3 threads), 8 bots nos sitios; A (regiao juntada E em lote, por espera de teste), C (fotos a cada 2 min
         com livro-caixa do Mekanism + contagem de itens), B (bau/bau preso/bau duplo/bau de ender abertos e quebrados pelo bot),
         D (corte de regiao em lote); 'stop'; guarda o mundo.
religar: parte do mundo guardado, 2 fotos, espera de teste em E, 'stop'.
"""
import argparse, json, os, re, shutil, sys, time

AQUI = os.path.dirname(os.path.abspath(__file__))
# Saidas (fotos, logs, mundos): P7_SAIDA ja definida no ambiente, ou --saida-geral. A copia de teste: P7_COPIA (ou a padrao do p7lib).
# O bot do caso B e o envoltorio p7b_bau_bot.py desta pasta (HOSHIE_BOT muda). Pasta tools/ do repositorio: HOSHIE_TOOLS.
_pre = argparse.ArgumentParser(add_help=False, allow_abbrev=False)   # sem abreviacao: "--saida X" nao pode virar --saida-geral (apagava as fotos ao guardar o mundo)
_pre.add_argument("--saida-geral")
_pa, _ = _pre.parse_known_args()
if _pa.saida_geral:
    os.environ["P7_SAIDA"] = os.path.abspath(_pa.saida_geral)
if "P7_SAIDA" not in os.environ:
    sys.exit("ERRO: defina P7_SAIDA ou passe --saida-geral <pasta> (onde ficam fotos, logs e mundos)")
os.environ.setdefault("HOSHIE_BOT", AQUI + "/p7b_bau_bot.py")
sys.path.insert(0, AQUI)
sys.path.insert(0, os.environ.get("HOSHIE_TOOLS", "/home/user/Hoshiestar/tools"))
import p7lib as L
import p7_sites as sites
import p7b_fotos as PF
import mundo_nbt as N

r = L.r
copia = L.COPIA
cl = copia + "/console.log"
ap = argparse.ArgumentParser()
ap.add_argument("--saida-geral", help="pasta das saidas (ou P7_SAIDA no ambiente)")
ap.add_argument("cenario")
ap.add_argument("--base", required=True)
ap.add_argument("--saida", required=True)
ap.add_argument("--rotulo", default=None)
ap.add_argument("--threads", type=int, default=3)
a = ap.parse_args()
rot = a.rotulo or a.cenario
logdir = L.SAIDA + "/logs-" + rot
os.makedirs(logdir, exist_ok=True)
FOTOS = L.SAIDA + "/fotos-" + rot
os.makedirs(FOTOS, exist_ok=True)

AX, AZ, MX, MY, MZ, LIVRO, CAIXA_CTL = PF.AX, PF.AZ, PF.MX, PF.MY, PF.MZ, PF.LIVRO, PF.CAIXA_CTL
PONTO = {s[0]: (s[1], s[2]) for s in sites.SITIOS}     # centro de cada sitio
JSONL = FOTOS + "/fotos.jsonl"


limpa = PF.limpa


def resp(c, espera=5):
    n = r.tamanho(cl)
    r.cmd(copia, c)
    time.sleep(espera)
    return [limpa(l) for l in L.lido_desde(cl, n).splitlines() if "sendRawMessage" in l]


def regioes():
    """[dict] de `hoshie regioes` (uma por regiao) + a linha de resumo (p7b_fotos.ler_regioes)."""
    out, resumo, _ = PF.ler_regioes(copia, 5)
    return out, resumo


id_regiao = PF.id_por_coordenada


def estado():
    t, d = L.estado(copia, 4)
    return d


def esperar(seg, foto_cada=120):
    fim = time.time() + seg
    while time.time() < fim:
        FT.talvez()
        time.sleep(min(3, max(0.2, fim - time.time())))


# ------------------------------------------------------------------ fotos (caso C): p7b_fotos.py
itens_sitios, tile_e_chao_em = PF.itens_sitios, PF.tile_e_chao_em


FT = PF.Fotos(copia, FOTOS, rot)


def janela_fase(seg, rotulo):
    """Media da fase nos ultimos `seg` s, pela diferenca de dois `estado` (os numeros do jogo sao medias desde o boot)."""
    s0 = estado()
    t0 = time.time()
    esperar(seg)
    s1 = estado()
    if not s0.get("ticks_com_lotes") is not None or "fase_ms" not in s0 or "fase_ms" not in s1:
        r.log("%s: sem leitura da fase" % rotulo)
        return None
    dt = s1["ticks_com_lotes"] - s0["ticks_com_lotes"]
    if dt <= 0:
        r.log("%s: nenhum tick com lotes na janela" % rotulo)
        return None
    f = lambda k: (s1[k] * s1["ticks_com_lotes"] - s0[k] * s0["ticks_com_lotes"]) / dt
    out = dict(rotulo=rotulo, ticks=dt, fase_ms=f("fase_ms"), lotes_ms=f("lotes_ms"), juncao_ms=f("juncao_ms"),
               lotes=s1.get("lotes"), tiles_lote=s1.get("tiles_lote"), elegiveis=s1.get("elegiveis"), guardas_ilegal=s1.get("guardas_ilegal"),
               delegados=s1.get("delegados"), sujos_fase=s1.get("sujos_fase"))
    r.log("JANELA %-28s %4d ticks com lotes: fase %.2f ms (lotes %.2f, juncao %.2f) por tick; ultimo tick: %s lotes, %s tiles; elegiveis %s" % (
        rotulo, dt, out["fase_ms"], out["lotes_ms"], out["juncao_ms"], out["lotes"], out["tiles_lote"], out["elegiveis"]))
    return out


def teste_espera(pontos, ms):
    for (x, z) in pontos:
        for l in resp("hoshie regioes teste %d %d %s" % (x, z, ms), 2):
            if "teste" in l:
                print("      " + l[:160], flush=True)


# ------------------------------------------------------------------ cenarios
def subir(threads, modo="paralelo"):
    # religar parte do mundo guardado: NAO apaga o playerdata (os itens que os bots pegaram dos baus tem de aparecer na contagem; revisao 7b, M3)
    L.preparar_copia(a.base, L.yml(modo=modo, classes="mesa,bau,bau_ender", threads=threads, parada=True, aquecimento=100, sinal=200), view=L.VIEW, apagar_playerdata=(a.cenario != "religar"))
    if not L.conferir_visao_arquivo(copia, L.VIEW):
        sys.exit("ERRO: visao")
    props = ["-Dhoshiestar.paralelo.teste=true", "-Dhoshiestar.orcamento.teste=true"]
    t_base = __import__("b_monta_paralelo").ler_level_dat(os.path.join(a.base, "level.dat")).get("Time", 0)
    sha = r.ligar(L.A, copia, props)
    r.log("cenario %s, rotulo %s, threads %d, jar sha256 %s, mundo base %s (Time %s)" % (a.cenario, rot, threads, sha, os.path.basename(a.base), t_base))
    t0 = time.time()
    bots = L.Bots(copia, logdir, sites.bot_posicoes())
    ok1 = bots.entrar(t0, 60)
    ok2 = bots.teleportar()
    r.log("bots entraram %s; nos sitios %s" % (ok1, ok2))
    time.sleep(45)
    if not L.conferir_visao_jogo(copia, L.VIEW):
        r.log("ERRO: visao no jogo diferente da fixada")
    return bots


def base_leituras(rotulo):
    ok, d = L.esperar_lotes(copia, 4, 300)
    regs, resumo = regioes()
    for g in regs:
        print("      " + g["texto"][:170], flush=True)
    r.log("%s: elegiveis %s de %s com tile; tiles na fase %s de %s validos; lotes %s com %s tiles" % (
        rotulo, d.get("elegiveis"), d.get("com_tile"), d.get("tiles_fase"), d.get("tiles_validos"), d.get("lotes"), d.get("tiles_lote")))
    return d, regs


def caso_a(regs):
    ge = id_regiao(regs, *PONTO["ParE1"])
    ge2 = id_regiao(regs, *PONTO["ParE2"])
    r.log("CASO A: regiao dos sitios E1 e E2: id %s e %s (a mesma: %s); caixa x %s..%s z %s..%s; %s chunks; %s tiles" % (
        ge and ge["id"], ge2 and ge2["id"], bool(ge and ge2 and ge["id"] == ge2["id"]), ge and ge["x0"], ge and ge["x1"], ge and ge["z0"], ge and ge["z1"], ge and ge["chunks"], ge and ge["tiles"]))
    res = []
    E = [PONTO["ParE1"]]
    A_ = [PONTO["SitioA"]]
    B_ = [PONTO["SitioB"]]
    C_ = [PONTO["SitioC"]]
    D_ = [PONTO["SitioD"]]
    plano = [("sem espera de teste", [], 0), ("D (inelegivel) 20 ms", D_, 20), ("E 20 ms", E, 20), ("A 20 ms", A_, 20),
             ("A+E 20 ms", A_ + E, 20), ("A+B+E 20 ms", A_ + B_ + E, 20), ("A+B+C+E 20 ms", A_ + B_ + C_ + E, 20)]
    for nome, pts, ms in plano:
        resp("hoshie regioes teste parar", 2)
        if pts:
            teste_espera(pts, ms)
        time.sleep(6)
        w = janela_fase(25, nome)
        if w:
            res.append(w)
        if nome in ("E 20 ms", "A 20 ms"):
            regs2, _ = regioes()
            for g in regs2:
                if g["rodada"] >= 5:
                    print("      regiao com rodada alta: " + g["texto"][:170], flush=True)
    resp("hoshie regioes teste parar", 3)
    json.dump(res, open(L.SAIDA + "/caso-a-%s.json" % rot, "w"), indent=1)
    return res


def caso_d(regs):
    ge = id_regiao(regs, *PONTO["ParE1"])
    r.log("CASO D: regiao E (id %s) em lote; espera de teste de 80 ms nela + modo cortar" % (ge and ge["id"]))
    linhas = []

    def ler(rotulo):
        rs, resumo = regioes()
        gE = id_regiao(rs, *PONTO["ParE1"])
        d = estado()
        l = "%-22s elegiveis %s lotes %s tiles_lote %s | %s | regiao E: %s" % (rotulo, d.get("elegiveis"), d.get("lotes"), d.get("tiles_lote"), (resumo or "")[:130], gE and gE["texto"][-120:])
        print("      " + l, flush=True)
        linhas.append(l)
    ler("antes")
    teste_espera([PONTO["ParE1"]], 80)
    for l in resp("hoshie regioes modo cortar", 2):
        print("      " + l[:200], flush=True)
    for k in range(9):
        esperar(8)
        ler("cortando +%d s" % ((k + 1) * 8 + 8))
    resp("hoshie regioes teste parar", 2)
    for l in resp("hoshie regioes modo medir", 2):
        print("      " + l[:200], flush=True)
    for k in range(5):
        esperar(8)
        ler("depois +%d s" % ((k + 1) * 8 + 4))
    open(L.SAIDA + "/caso-d-%s.txt" % rot, "w").write("\n".join(linhas) + "\n")


def caso_b(bots):
    """Bot SitioA abre, fecha e quebra baus de uma mini-base do sitio A (regiao A, em lote)."""
    nome = "SitioA"
    ox, oz = sites.cantos(next(s for s in sites.SITIOS if s[0] == nome))[0]
    alvos = [("bau", (ox + 1, 4, oz + 1), True), ("bau duplo (metade)", (ox + 3, 4, oz + 1), False),
             ("bau preso", (ox + 1, 4, oz + 3), True), ("bau de ender", (ox + 3, 4, oz + 3), True)]
    bx, by, bz = ox + 2, 4, oz + 2
    r.log("CASO B: bot %s vai para %d,%d,%d (dentro da mini-base 0 do sitio A: ox %d oz %d)" % (nome, bx, by, bz, ox, oz))
    r.cmd(copia, "gamemode 1 " + nome)
    for _ in range(6):
        r.cmd(copia, "tp %s %d %d %d" % (nome, bx, by, bz))
        time.sleep(8)
        pos = re.findall(r"\[%s\] teleportado para (-?[\d.]+) (-?[\d.]+) (-?[\d.]+)" % nome, bots.lido())
        if pos and abs(float(pos[-1][0]) - bx) < 3 and abs(float(pos[-1][2]) - bz) < 3:
            break
    r.log("bot em %s" % (pos[-1],) if pos else "bot em ?")
    time.sleep(30)    # chunks em volta e lote assentam
    d0 = estado()
    r.log("B base (bot na mini-base): elegiveis %s lotes %s tiles_lote %s; guardas_ilegal %s delegados %s sujos_fase %s" % (
        d0.get("elegiveis"), d0.get("lotes"), d0.get("tiles_lote"), d0.get("guardas_ilegal"), d0.get("delegados"), d0.get("sujos_fase")))
    antes_foto = FT.tirar("b-antes", manter=True)
    ant_mundo = FOTOS + "/b-antes"
    conteudo = {}
    for tipo, p, quebra in alvos:
        t, c = tile_e_chao_em(ant_mundo, p)
        conteudo[tipo] = (t, c)
        r.log("B conteudo antes do %s em %s: tile %s; chao ate 3 blocos %s" % (tipo, p, t, c))
    resultados = []
    for tipo, p, quebra in alvos:
        x, y, z = p
        print("  >> %s em %s" % (tipo, p), flush=True)
        kb = estado()
        antes = len(bots.lido())
        with open(bots.cmds, "a") as f:
            f.write("BAU %s %d %d %d 500 -1\n" % (nome, x, y, z))
        ab = False
        t_ab = None
        for _ in range(60):
            time.sleep(1)
            novo = bots.lido()[antes:]
            if "BAU FALHA" in novo:
                break
            if "janela" in novo and "aberta" in novo and not ab:
                ab, t_ab = True, time.time()
                break
        leit = {}
        if ab:
            time.sleep(4)
            leit["aberto +4s"] = estado()
            time.sleep(8)
            leit["aberto +14s"] = estado()
            m = resp("hoshie paralelo motivos 40", 4)
            leit["motivos_abertos"] = [l.strip()[:200] for l in m if re.search(r"bau|chest|aberto|tampa|jogador|G\d", l, re.I)][:8]
        fim = time.time() + 60
        while time.time() < fim and "BAU ok" not in bots.lido()[antes:] and "BAU FALHA" not in bots.lido()[antes:]:
            time.sleep(1)
        t_fech = time.time()
        for k, dt in (("fechado +1s", 0), ("fechado +6s", 5), ("fechado +16s", 10)):
            time.sleep(dt if dt else 0)
            leit[k] = estado()
        linhas = [l for l in bots.lido()[antes:].splitlines() if "BAU" in l]
        for l in linhas:
            print("    " + l, flush=True)

        def mostra(k):
            d = leit.get(k) or {}
            return "lotes %s tiles_lote %s elegiveis %s sujos %s ilegal %s delegados %s" % (d.get("lotes"), d.get("tiles_lote"), d.get("elegiveis"), d.get("sujos_fase"), d.get("guardas_ilegal"), d.get("delegados"))
        r.log("B %s: ANTES %s" % (tipo, "lotes %s tiles_lote %s elegiveis %s" % (kb.get("lotes"), kb.get("tiles_lote"), kb.get("elegiveis"))))
        for k in ("aberto +4s", "aberto +14s", "fechado +1s", "fechado +6s", "fechado +16s"):
            r.log("B %s: %-13s %s" % (tipo, k, mostra(k)))
        if leit.get("motivos_abertos"):
            for l in leit["motivos_abertos"]:
                print("      motivos: " + l, flush=True)
        resultados.append(dict(tipo=tipo, pos=p, abriu=ab, antes=dict(lotes=kb.get("lotes"), tiles_lote=kb.get("tiles_lote")), leituras={k: v for k, v in leit.items() if k != "motivos_abertos"}, motivos=leit.get("motivos_abertos"), bot=linhas))
        if quebra:
            antes = len(bots.lido())
            with open(bots.cmds, "a") as f:
                f.write("BAU %s %d %d %d 20 1\n" % (nome, x, y, z))
            fim = time.time() + 60
            while time.time() < fim and "BAU ok" not in bots.lido()[antes:] and "BAU FALHA" not in bots.lido()[antes:]:
                time.sleep(1)
            for l in [l for l in bots.lido()[antes:].splitlines() if "BAU" in l]:
                print("    " + l, flush=True)
            time.sleep(5)
            dq = estado()
            r.log("B %s: DEPOIS DE QUEBRAR lotes %s tiles_lote %s elegiveis %s sujos %s ilegal %s delegados %s" % (
                tipo, dq.get("lotes"), dq.get("tiles_lote"), dq.get("elegiveis"), dq.get("sujos_fase"), dq.get("guardas_ilegal"), dq.get("delegados")))
            resultados[-1]["depois_quebrar"] = dict(lotes=dq.get("lotes"), tiles_lote=dq.get("tiles_lote"), sujos=dq.get("sujos_fase"), ilegal=dq.get("guardas_ilegal"), delegados=dq.get("delegados"))
            ft = FT.tirar("b-depois-" + tipo.replace(" ", "_"), manter=True)
            t_dep, c_dep = tile_e_chao_em(FOTOS + "/b-depois-" + tipo.replace(" ", "_"), p)
            t_ant, c_ant = conteudo[tipo]
            resultados[-1]["itens"] = dict(tile_antes=t_ant, chao_antes=c_ant, tile_depois=t_dep, chao_depois=c_dep)
            r.log("B %s: itens: tile antes %s | tile depois %s | chao antes %s | chao depois %s" % (tipo, t_ant, t_dep, c_ant, c_dep))
    json.dump(resultados, open(L.SAIDA + "/caso-b-%s.json" % rot, "w"), indent=1, default=str)
    # volta o bot para o lugar de sempre
    bx0, bz0 = sites.bot_pos(next(s for s in sites.SITIOS if s[0] == nome))[1:]
    r.cmd(copia, "tp %s %d 6 %d" % (nome, bx0, bz0))
    return resultados


def contadores(rotulo):
    t, d = L.estado(copia, 5)
    z = {k: d.get(k) for k in ["guardas_ilegal", "delegados", "portao", "portao_monitor", "es_chunks", "falhas", "invariantes", "emergencias", "descartados", "despejos", "mortas", "abortadas", "sujos_fase"]}
    r.log("CONTADORES %s: %s; fases %s lotes_publicados %s acordadas %s; modo %s" % (rotulo, z, d.get("fases"), d.get("publicados"), d.get("acordadas"), d.get("modo")))
    L.mostrar(t)
    return d, z


def fim_boot(bots, saida):
    bots.sair()
    time.sleep(3)
    ok = r.parar(copia, dumps_em=logdir)
    r.guardar(copia, saida)
    shutil.copyfile(cl, saida + "-console.log")
    cr = sorted(os.listdir(copia + "/crash-reports")) if os.path.isdir(copia + "/crash-reports") else []
    r.log("crash-reports na copia: %d (os 3 antigos de 13:24 etc. nao sao deste boot: ultimo %s)" % (len(cr), cr[-1] if cr else None))
    r.log("fim do cenario %s; parada limpa: %s" % (a.cenario, ok))
    return ok


def main():
    saida = os.path.abspath(a.saida)
    bots = subir(a.threads)
    if a.cenario == "main":
        d0, regs = base_leituras("MAIN base")
        ctl = id_regiao(regs, AX, AZ)
        ge = id_regiao(regs, *PONTO["ParE1"])
        r.log("regiao do controle (spawn): %s" % (ctl and ctl["texto"][:170]))
        FT.ids_contar = [g["id"] for g in (ctl, ge) if g]
        FT.tirar("t0")
        FT.tirar("t0b")
        res_a = caso_a(regs)
        esperar(20)
        res_d = caso_d(regs)
        esperar(10)
        caso_b(bots)
        esperar(60)
        d, z = contadores("antes de parar")
        FT.tirar("final", manter=True)
        regs, resumo = regioes()
        r.log("regioes no fim: %s" % resumo)
        r.cmd(copia, "hoshie paralelo motivos 12")
        time.sleep(4)
    else:   # religar
        d0, regs = base_leituras("RELIGAR base")
        ctl = id_regiao(regs, AX, AZ)
        ge = id_regiao(regs, *PONTO["ParE1"])
        FT.ids_contar = [g["id"] for g in (ctl, ge) if g]
        FT.tirar("r0")
        esperar(60)
        w = []
        resp("hoshie regioes teste parar", 2)
        teste_espera([PONTO["ParE1"]], 20)
        time.sleep(6)
        w.append(janela_fase(25, "religar: E 20 ms"))
        resp("hoshie regioes teste parar", 3)
        FT.tirar("r1")
        d, z = contadores("religar, antes de parar")
        json.dump(w, open(L.SAIDA + "/religar-a-%s.json" % rot, "w"), indent=1)
    ok = fim_boot(bots, saida)
    # contagem offline do mundo guardado
    res = FT.contar(saida)
    res.update(rot="mundo-guardado", livro=None, quando=time.strftime("%H:%M:%S"))
    open(JSONL, "a").write(json.dumps(res) + "\n")
    r.log("mundo guardado %s: controle itens=%d energia_nbt=%.1f; itens em tiles nos sitios=%d (chao %d)" % (
        os.path.basename(saida), res["ctl_itens"], res["ctl_energia"], res["sitios_tiles"], res["sitios_chao"]))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
