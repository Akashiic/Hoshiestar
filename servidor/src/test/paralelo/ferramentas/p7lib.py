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
COPIA = P + "/copia"
BOT = os.environ.get("HOSHIE_BOT", "/home/user/Hoshiestar/tools/bot_anda.py")
JAR = S + "/degrauB/p6c/jar-p6c.jar"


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


def preparar_copia(base_mundo, texto_yml, view=4):
    """Restaura o mundo base na copia, tira os arquivos de jogador, escreve hoshiestar.yml e a distancia de visao."""
    if r.algum_servidor():
        sys.exit("ERRO: ha servidor de teste ligado: nao mexo na copia (um por vez)")
    if not os.path.isfile(os.path.join(base_mundo, "level.dat")):
        sys.exit("ERRO: %s nao tem level.dat: nao restauro (a copia nao e apagada)" % base_mundo)
    r.restaurar(COPIA, base_mundo)
    pd = os.path.join(COPIA, r.MUNDO, "playerdata")
    if os.path.isdir(pd):
        for f in os.listdir(pd):
            os.remove(os.path.join(pd, f))
    open(COPIA + "/hoshiestar.yml", "w").write(texto_yml)
    p = COPIA + "/server.properties"
    s = open(p).read()
    s = re.sub(r"(?m)^view-distance=.*$", "view-distance=%d" % view, s)
    open(p, "w").write(s)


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
                pos = re.findall(r"\[%s\] teleportado para (-?[\d.]+) " % re.escape(n), txt)
                if pos and abs(float(pos[-1]) - x) < 10:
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
