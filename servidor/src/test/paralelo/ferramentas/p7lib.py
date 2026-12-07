#!/usr/bin/env python3
"""Hoshiestar - passo 7 do Degrau B: peças comuns dos boots (copia de teste, config, bots nos sitios, leitura do 'estado').
Nunca imprime valor de config da copia (so 'ligado/desligado' e o que o proprio roteiro escreveu). Sem kill: os
cenarios que usam SIGTERM (caso (a) do CLAUDE.md) registram cada uso com 'KILL REGISTRADO'."""
import os
import re
import shutil
import subprocess
import sys
import time

S = os.environ.get("HOSHIE_SCRATCH", "/tmp/claude-0/-home-user-Hoshiestar/86b4be55-47d2-5167-8109-96ebc6889fd2/scratchpad")
AQUI = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, AQUI)
import b_roteiro_paralelo as r  # noqa: E402
import p7_sites as sites  # noqa: E402

P = S + "/degrauB/p7"
# A copia de teste fica em P/copia, ou onde P7_COPIA mandar (o teste de 24 h usa uma propria, para nao brigar com a dos boots curtos).
COPIA = os.environ.get("P7_COPIA", P + "/copia")
# Onde ficam as SAIDAS (remover.txt, consoles, mundos novos, logs de bots). Por padrao P (como no passo 7); para um
# trabalho novo (7b) defina P7_SAIDA e o material do passo 7 nao e tocado. A copia e as bases de entrada ficam em P.
SAIDA = os.environ.get("P7_SAIDA", P)
os.makedirs(SAIDA, exist_ok=True)
VIEW = 4          # distancia de visao dos testes (spigot.yml e server.properties recebem este MESMO valor)
BOT = os.environ.get("HOSHIE_BOT", "/home/user/Hoshiestar/tools/bot_anda.py")
JAR = os.environ.get("HOSHIE_JAR", S + "/degrauB/p6c/jar-p6c.jar")


class A:
    jar = JAR
    raiz = "/home/user/Hoshiestar"
    memoria = "8G"


def yml(modo="paralelo", classes="mesa,bau,bau_ender", threads=3, parada=True, extra_paralelo="", extra_parada="",
        aquecimento=100, sinal=200, ao_falhar=None, ao_violar=None, orcamento="medir", paralelo=True):
    """Texto do hoshiestar.yml da copia (so as chaves que o teste usa; o resto fica no padrao)."""
    s = "orcamento:\n  ligado: true\n  modo: %s\n" % orcamento
    s += "parada:\n  ligado: %s\n%s" % ("true" if parada else "false", extra_parada)
    s += "chunkmap:\n  cache4Seguro: true\n"
    if paralelo:
        s += "paralelo:\n  ligado: true\n  modo: %s\n  dimensao: 0\n  threads: %d\n  classes: \"%s\"\n" % (modo, threads, classes)
        s += "  aquecimento_ticks: %d\n  sinal_ticks: %d\n" % (aquecimento, sinal)
        if ao_falhar:
            s += "  ao_falhar: %s\n" % ao_falhar
        if ao_violar:
            s += "  ao_violar: %s\n" % ao_violar
        s += extra_paralelo
    return s


def _inteiros_da_chave(texto, padrao):
    return [int(m.group(2)) for m in re.finditer(padrao, texto)]


_RE_SPIGOT = r"(?m)^(\s+view-distance:)[ \t]*(-?\d+)[ \t]*$"
_RE_PROPS = r"(?m)^(view-distance=)(-?\d+)[ \t]*$"


def fixar_visao(copia, view):
    """Escreve o MESMO view-distance no server.properties e no spigot.yml da copia (o que vale e o do spigot.yml: o
    server.properties so e o padrao quando a chave nao existe; causa-passo7 E1). A chave do spigot.yml tem de existir
    uma vez so (uma secao de mundo sobrescreveria a 'default'). Imprime so o valor que ESTE roteiro escreveu."""
    p = copia + "/server.properties"
    s = open(p).read()
    if re.search(r"(?m)^view-distance=", s):
        s = re.sub(r"(?m)^view-distance=.*$", "view-distance=%d" % view, s)
    else:
        s += "view-distance=%d\n" % view
    open(p, "w").write(s)
    sp = copia + "/spigot.yml"
    if os.path.isfile(sp):
        t = open(sp).read()
        n = len(re.findall(r"(?m)^\s+view-distance:", t))
        if n != 1:
            sys.exit("ERRO: o spigot.yml da copia tem %d chaves view-distance (esperava 1); nao mexo" % n)
        t = re.sub(r"(?m)^(\s+view-distance:).*$", lambda m: m.group(1) + " %d" % view, t)
        open(sp, "w").write(t)
        r.log("distancia de visao fixada em %d: server.properties e spigot.yml" % view)
    else:
        r.log("distancia de visao fixada em %d no server.properties; spigot.yml ainda nao existe (nasce com este valor no 1o boot)" % view)


def conferir_visao_arquivo(copia, view):
    """Confere (sem imprimir valor de config) que server.properties e spigot.yml tem exatamente `view`. Se o spigot.yml
    ainda nao existe, so o server.properties conta. Devolve True/False e imprime igual/diferente."""
    ok = True
    props = open(copia + "/server.properties").read()
    vp = _inteiros_da_chave(props, _RE_PROPS)
    ok_p = vp == [view]
    sp = copia + "/spigot.yml"
    if os.path.isfile(sp):
        vs = _inteiros_da_chave(open(sp).read(), _RE_SPIGOT)
        ok_s = vs == [view]
        extra = "spigot.yml: %s" % ("igual" if ok_s else "DIFERENTE")
    else:
        ok_s, extra = True, "spigot.yml: ainda nao existe"
    ok = ok_p and ok_s
    r.log("visao fixada (arquivos): server.properties: %s; %s" % ("igual" if ok_p else "DIFERENTE", extra))
    return ok


_RE_REGIAO_VISAO = re.compile(r"#(\d+) dim (-?\d+) x (-?\d+)\.\.(-?\d+) z (-?\d+)\.\.(-?\d+) \| (\d+) chunks")


def avaliar_visao(txt, view, bots=None):
    """Funcao pura (sem servidor): le as linhas de 'hoshie regioes' e diz se a visao fixada aparece. Devolve
    (ok, conferidas [(id, chunks)], ignoradas [(id, chunks, motivo)], bots_sem_regiao [(x, z)]).
    Hoshiestar (Degrau C, passo 2; defeito 2 do relatorio do B, secao 6.5): a conferencia antiga exigia que NENHUMA regiao da dimensao 0
    tivesse menos de (2*view+1)^2 chunks, e o chunk (0,0), gerado por algum codigo que nao e a visao de bot, formava uma regiao de 1 chunk e
    dava alerta falso (blocos 2 e 4). Agora:
      * `bots` = [(x, z)] posicoes dos bots: so as regioes que contem um bot sao conferidas (minimo (2*view+1)^2 em cada uma); bot cuja
        regiao nao esta na lista (so as 10 mais pesadas saem) vai em bots_sem_regiao e a conferencia NAO passa (nao conferido nao e ok);
      * sem `bots`: confere todas as regioes da dimensao 0 menos a de 1 chunk que contem o chunk (0,0).
    Nos dois casos e preciso que alguma regiao tenha EXATAMENTE (2*view+1)^2 chunks (prova de que e este o valor, e nao um maior)."""
    esperado = (2 * view + 1) ** 2
    regs = []
    for m in _RE_REGIAO_VISAO.finditer(txt):
        i, dim, x0, x1, z0, z1, n = [int(v) for v in m.groups()]
        if dim == 0:
            regs.append((i, x0, x1, z0, z1, n))
    conferidas, ignoradas, sem = [], [], []
    if bots:
        for (i, x0, x1, z0, z1, n) in regs:
            if any(x0 <= bx <= x1 and z0 <= bz <= z1 for bx, bz in bots):
                conferidas.append((i, n))
            else:
                ignoradas.append((i, n, "sem bot"))
        sem = [(bx, bz) for bx, bz in bots if not any(x0 <= bx <= x1 and z0 <= bz <= z1 for (_, x0, x1, z0, z1, _) in regs)]
    else:
        for (i, x0, x1, z0, z1, n) in regs:
            if n <= 1 and x0 <= 0 <= x1 and z0 <= 0 <= z1:
                ignoradas.append((i, n, "so o chunk (0,0)"))
            else:
                conferidas.append((i, n))
    todas = [n for (_, _, _, _, _, n) in regs]
    ok = bool(conferidas) and not sem and esperado in todas and min(n for _, n in conferidas) >= esperado
    return ok, conferidas, ignoradas, sem


def conferir_visao_jogo(copia, view, limite=150, bots=None):
    """Depois de os bots entrarem: 'hoshie regioes' tem de mostrar (2*view+1)^2 chunks em alguma regiao de 1 bot so e
    nenhuma conferida com menos que isso (os chunks demoram a carregar: repete ate `limite` s). E o que o JOGO enxerga; se o
    spigot.yml tivesse outro valor, nenhuma regiao teria exatamente esse numero. Ver avaliar_visao (regioes conferidas, `bots`)."""
    esperado = (2 * view + 1) ** 2
    fim = time.time() + limite
    res = (False, [], [], [])
    while True:
        cl = copia + "/console.log"
        n = r.tamanho(cl)
        r.cmd(copia, "hoshie regioes")
        time.sleep(5)
        txt = lido_desde(cl, n)
        res = avaliar_visao(txt, view, bots)
        if res[0] or time.time() > fim:
            break
        time.sleep(10)
    ok, conf, ign, sem = res
    r.log("visao fixada (jogo): chunks por regiao conferida %s; ignoradas (nao conferidas) %s; bots sem regiao na lista %s; esperado %d numa regiao de 1 bot e nenhuma conferida abaixo: %s" % (
        sorted(c for _, c in conf), ["#%d (%d chunks, %s)" % t for t in ign], sem, esperado, "ok" if ok else "FALHOU"))
    return ok


def preparar_copia(base_mundo, texto_yml, view=VIEW, apagar_playerdata=True):
    """Restaura o mundo base na copia, escreve hoshiestar.yml e a distancia de visao. Por padrao tira os arquivos de
    jogador (boot a partir de uma base: os bots entram limpos). Para RELIGAR a partir de um mundo guardado e ainda contar
    os itens que foram para o inventario dos bots, passe apagar_playerdata=False (revisao do 7b, M3)."""
    if r.algum_servidor():
        sys.exit("ERRO: ha servidor de teste ligado: nao mexo na copia (um por vez)")
    if not os.path.isfile(os.path.join(base_mundo, "level.dat")):
        sys.exit("ERRO: %s nao tem level.dat: nao restauro (a copia nao e apagada)" % base_mundo)
    r.restaurar(COPIA, base_mundo)
    if apagar_playerdata:
        pd = os.path.join(COPIA, r.MUNDO, "playerdata")
        if os.path.isdir(pd):
            for f in os.listdir(pd):
                os.remove(os.path.join(pd, f))
    open(COPIA + "/hoshiestar.yml", "w").write(texto_yml)
    fixar_visao(COPIA, view)


def lido_desde(cl, n):
    with open(cl, errors="replace") as f:
        f.seek(n)
        return f.read()


class Bots:
    """Bots do bot_anda.py, um por sitio, parados; tp pelo console."""

    def __init__(self, copia, logdir, nomes_pos, rota="parado", tamanho=None, tempo=0):
        self.copia = copia
        self.cmds = logdir + "/bots.cmds"
        self.log = logdir + "/bots.log"
        self.out = logdir + "/bots.out"
        self.nomes_pos = nomes_pos     # [(nome, x, z)]
        self.rota = rota
        self.tamanho = tamanho
        self.tempo = tempo

    def lido(self):
        try:
            return open(self.log, errors="replace").read()
        except OSError:
            return ""

    def entrar(self, t0, minimo=60):
        time.sleep(max(0, minimo - (time.time() - t0)))
        n = len(self.nomes_pos)
        for tentativa in range(4):
            open(self.cmds, "w").close()
            open(self.log, "w").close()
            args = [sys.executable, "-I", BOT, "--nomes", ",".join(x[0] for x in self.nomes_pos), "--rota", self.rota,
                    "--tempo", str(self.tempo), "--cmds", self.cmds, "--log", self.log, "--espera-entrada", "150",
                    "--espaco", "3", "--visao", "4"]
            if self.tamanho:
                args += ["--tamanho", str(self.tamanho)]
            subprocess.Popen(args, stdout=open(self.out, "a"), stderr=subprocess.STDOUT, start_new_session=True)
            fim = time.time() + 240
            while time.time() < fim and self.lido().count("join game") < n and "todos encerrados" not in self.lido():
                time.sleep(2)
            if self.lido().count("join game") == n:
                break
            with open(self.cmds, "a") as f:
                f.write("SAIR\n")
            time.sleep(15)
            open(self.cmds, "w").close()
            time.sleep(30)
        r.log("bots no jogo: %d de %d" % (self.lido().count("join game"), n))
        return self.lido().count("join game") == n

    def teleportar(self, y=6, tentativas=10):
        time.sleep(5)
        for n, x, z in self.nomes_pos:
            r.cmd(self.copia, "gamemode 1 " + n)
        ok = 0
        for tent in range(tentativas):
            for n, x, z in self.nomes_pos:
                r.cmd(self.copia, "tp %s %d %d %d" % (n, x, y, z))
            time.sleep(15)
            txt = self.lido()
            ok = 0
            for n, x, z in self.nomes_pos:
                pos = re.findall(r"\[%s\] teleportado para (-?[\d.]+) (-?[\d.]+) (-?[\d.]+)" % re.escape(n), txt)
                if pos and abs(float(pos[-1][0]) - x) < 10 and abs(float(pos[-1][2]) - z) < 10:
                    ok += 1
            if ok == len(self.nomes_pos):
                break
        r.log("bots nos sitios: %d de %d" % (ok, len(self.nomes_pos)))
        return ok == len(self.nomes_pos)

    def sair(self):
        with open(self.cmds, "a") as f:
            f.write("SAIR\n")


def estado(copia, espera=4):
    """Roda 'hoshie paralelo estado' e devolve (texto, dicionario com o que o roteiro sabe ler)."""
    cl = copia + "/console.log"
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo estado")
    time.sleep(espera)
    txt = lido_desde(cl, n)
    d = {}
    m = re.search(r"regioes elegiveis (\d+) de (\d+) com tile; tiles no contexto da fase (\d+) de (\d+) validos", txt)
    if m:
        d["elegiveis"], d["com_tile"], d["tiles_fase"], d["tiles_validos"] = [int(x) for x in m.groups()]
    m = re.search(r"paralelo, ultimo tick: lotes (\d+) com (\d+) tile\(s\); somados: (\d+) lotes, (\d+) tiles, em (\d+) ticks com lotes", txt)
    if m:
        d["lotes"], d["tiles_lote"], d["soma_lotes"], d["soma_tiles"], d["ticks_com_lotes"] = [int(x) for x in m.groups()]
    m = re.search(r"fase: ([0-9.]+) ms por tick com lotes \(lotes ([0-9.]+), juncao ([0-9.]+)\)", txt)
    if m:
        d["fase_ms"], d["lotes_ms"], d["juncao_ms"] = [float(x) for x in m.groups()]
    m = re.search(r"guardas \(seria ilegal na fase = violacao \+ portao\): (\d+); adiados: (\d+); sujas: (\d+)", txt)
    if m:
        d["guardas_ilegal"], d["adiados"], d["sujas"] = [int(x) for x in m.groups()]
    m = re.search(r"falhas na fase (\d+); invariantes da fase quebrados (\d+); emergencias \(erro nosso\) (\d+); lotes descartados \(fase esquecida\) (\d+)", txt)
    if m:
        d["falhas"], d["invariantes"], d["emergencias"], d["descartados"] = [int(x) for x in m.groups()]
    m = re.search(r"fases (\d+) \(vazias (\d+), esquecidas em MONTANDO (\d+)\); lotes publicados (\d+); threads acordadas (\d+)", txt)
    if m:
        d["fases"], d["fases_vazias"], d["esquecidas"], d["publicados"], d["acordadas"] = [int(x) for x in m.groups()]
    m = re.search(r"espera da thread do servidor na barreira: ([0-9.]+) ms por fase em media, pior ([0-9.]+) ms, em (\d+) fase\(s\); despejos \(fatia de espera vencida\) (\d+); threads de regiao mortas (\d+); fases abortadas (\d+)", txt)
    if m:
        d["espera_media_ms"], d["espera_pior_ms"], d["espera_fases"] = float(m.group(1)), float(m.group(2)), int(m.group(3))
        d["despejos"], d["mortas"], d["abortadas"] = int(m.group(4)), int(m.group(5)), int(m.group(6))
    m = re.search(r"pedidos delegados \(violacoes\) (\d+) \(aninhados (\d+), fora de lugar (\d+)\); esperas no portao (\d+) \(pela excecao do monitor (\d+)\); threads de E/S de chunks numa guarda com a fase rodando (\d+); adiados anotados por thread de regiao (\d+); leituras conferidas (\d+)", txt)
    if m:
        (d["delegados"], d["aninhados"], d["fora_de_lugar"], d["portao"], d["portao_monitor"], d["es_chunks"],
         d["adiados_regiao"], d["leituras"]) = [int(x) for x in m.groups()]
    # revisao da correcao do I1, m-A: a conferencia das fotos dos invariantes dispensada
    m = re.search(r"fotos dos invariantes: fases sem conferencia (\d+); diferencas descontadas (\d+); escritas de fora \(hora anotada\) (\d+)", txt)
    if m:
        d["sem_conferencia"], d["descontadas"], d["escritas_fora"] = [int(x) for x in m.groups()]
    m = re.search(r"lotes sujos na fase (\d+); pulados na reconferencia (\d+); barrados pelo firewall no despacho (\d+)", txt)
    if m:
        d["sujos_fase"], d["pulados"], d["barrados"] = [int(x) for x in m.groups()]
    m = re.search(r"lotes em serie na juncao (\d+) \((\d+) tiles\)", txt)
    if m:
        d["serie_juncao"], d["serie_juncao_tiles"] = int(m.group(1)), int(m.group(2))
    m = re.search(r"tiles no contexto da fase.*?\(sem regiao: (\d+); invalidos ignorados: (\d+); barrados pelo firewall: (\d+)\); lotes sujos (\d+)", txt)
    if m:
        d["sem_regiao"], d["invalidos"] = int(m.group(1)), int(m.group(2))
    m = re.search(r"fase paralela: (\d+) thread\(s\) de regiao \[([^\]]*)\]; estado (\w+)", txt)
    if m:
        d["threads"], d["threads_estado"], d["fase_estado"] = int(m.group(1)), m.group(2), m.group(3)
    m = re.search(r"modo efetivo: (\w+)", txt)
    if m:
        d["modo"] = m.group(1)
    return txt, d


def mostrar(txt, chaves=("modo efetivo", "ultimo tick", "fase paralela", "espera da thread", "pedidos delegados", "guardas (",
                          "paralelo, ultimo", "falhas na fase", "  fase:", "invariantes")):
    for l in txt.splitlines():
        if any(k in l for k in chaves):
            print("    " + l[:900], flush=True)


def esperar_lotes(copia, minimo_lotes=1, limite=300):
    """Espera o estado mostrar pelo menos `minimo_lotes` lotes no ultimo tick."""
    fim = time.time() + limite
    d = {}
    while time.time() < fim:
        _, d = estado(copia)
        if d.get("lotes", 0) >= minimo_lotes:
            r.log("lotes na fase: %s lote(s), %s tile(s) no ultimo tick; elegiveis %s de %s" % (d["lotes"], d["tiles_lote"], d.get("elegiveis"), d.get("com_tile")))
            return True, d
        time.sleep(6)
    r.log("ERRO: menos de %d lote(s) na fase em %d s (ultimo estado: %s)" % (minimo_lotes, limite, d))
    return False, d
