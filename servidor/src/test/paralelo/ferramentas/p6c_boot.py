#!/usr/bin/env python3
"""Passo 6 do Degrau B: um boot de teste por cenario, na copia nova (degrauB/p6/copia), a partir de um mundo base (a base
nunca e alterada: o mundo e copiado para a copia a cada boot; e o backup). Bots parados mantem as ilhas carregadas.

Uso: p6_boot.py <cenario> <base> <saida-mundo>
  vazia         modo paralelo SEM classe liberada (fase vazia): contadores, custo (JFR 5 min), dump das classes finais; stop
  violacao      onda 1; 'injetar escrever' e 'injetar carregar' no mesmo tick; espera o crash e a saida da JVM
  erro          onda 1; 'injetar erro'; espera o crash e a saida da JVM
  erro_serie    onda 1; 'injetar erro_serie'; espera a saida da JVM
  dormir_stop   onda 1; 'injetar dormir 20000' (despejos de 5 em 5 s); depois 'dormir 8000' e 'stop' com a fase rodando
  sigterm       onda 1; 'injetar dormir 8000' e SIGTERM com a fase rodando (parada ligada: caso normal)
  sigterm_preso onda 1, parada.espera_laco_segundos reduzido; 'injetar dormir 120000' e SIGTERM: o gancho aborta a fase
  vigia_spigot  onda 1, prazo do vigia do Spigot reduzido na copia; 'injetar dormir 120000': o vigia pede a saida
  recusa        modo paralelo com parada.ligado: false: o boot recusa; stop
SIGTERM (kill -TERM) so nos cenarios sigterm e sigterm_preso: e o caso (a) do CLAUDE.md (o teste da propria parada por
SIGTERM). Cada uso e impresso com "KILL REGISTRADO". Nunca imprime valor de config da copia."""
import os, re, shutil, signal, subprocess, sys, time
S = "/tmp/claude-0/-home-user-Hoshiestar/86b4be55-47d2-5167-8109-96ebc6889fd2/scratchpad"
sys.path.insert(0, S + "/fork/Crucible/src/test/paralelo/ferramentas")
import b_roteiro_paralelo as r
P = S + "/degrauB/p6c/boot"
copia = P + "/copia"
BOT = "/home/user/Hoshiestar/tools/bot_anda.py"
ILHAS = [("P3A", 4000, 4000), ("P3B", -3000, 3000), ("P3C", 3000, -3000)]


class A:
    jar = S + "/degrauB/p6c/jar-p6c.jar"  # o jar da correcao do passo 6 (copia guardada do build rapido); ligar() o copia para a copia
    raiz = "/home/user/Hoshiestar"
    memoria = "8G"


cenario, base, saida = sys.argv[1], os.path.abspath(sys.argv[2]), os.path.abspath(sys.argv[3])
ONDA1 = cenario not in ("vazia", "recusa")
yml = """orcamento:
  ligado: true
  modo: medir
parada:
  ligado: %s
%schunkmap:
  cache4Seguro: true
paralelo:
  ligado: true
  modo: paralelo
  dimensao: 0
  threads: 3
  classes: "%s"
  aquecimento_ticks: 100
  sinal_ticks: 200
""" % ("false" if cenario == "recusa" else "true", "  espera_laco_segundos: 5\n" if cenario in ("sigterm_preso", "sigterm_delegado") else "",
       "mesa,bau,bau_ender" if ONDA1 else "")
r.restaurar(copia, base)
# as posicoes salvas dos bots saem do mundo de trabalho (senao sao expulsos por "voo" ao entrar ja na ilha)
pd = os.path.join(copia, r.MUNDO, "playerdata")
if os.path.isdir(pd):
    for f in os.listdir(pd):
        os.remove(os.path.join(pd, f))
open(copia + "/hoshiestar.yml", "w").write(yml)
cl = copia + "/console.log"


def spigot(vigia):
    """Prazo do vigia do Spigot na copia (so o cenario vigia_spigot o reduz; o arquivo original e guardado e devolvido
    no fim). Nao imprime valores: so feito/nao feito."""
    p = copia + "/spigot.yml"
    guardado = P + "/spigot.yml.antes-do-vigia"
    if not vigia:
        if os.path.isfile(guardado):
            shutil.copyfile(guardado, p)
            os.remove(guardado)
            r.log("spigot.yml da copia: devolvido ao que era")
        return True
    if not os.path.isfile(p):
        r.log("spigot.yml da copia nao existe ainda (primeiro boot?)")
        return False
    shutil.copyfile(p, guardado)
    s = open(p).read()
    ok = True
    script = "./reinicio-da-sonda.sh" if cenario == "vigia_script" else "./nao-existe-de-proposito.sh"
    if cenario == "vigia_script":
        with open(copia + "/reinicio-da-sonda.sh", "w") as f:
            f.write("#!/bin/sh\n# script de reinicio do teste: existe, mas nao religa nada\nexit 0\n")
        os.chmod(copia + "/reinicio-da-sonda.sh", 0o755)
    for chave, valor in (("timeout-time", "20"), ("restart-on-crash", "true"), ("restart-script", script)):
        s, n = re.subn(r"(?m)^(\s+%s:).*$" % re.escape(chave), lambda m: m.group(1) + " " + valor, s)
        ok &= n == 1
    open(p, "w").write(s)
    r.log("spigot.yml da copia: prazo do vigia reduzido, reinicio ligado e script de reinicio %s: %s" % ("EXISTENTE (./reinicio-da-sonda.sh, que so faz exit 0)" if cenario == "vigia_script" else "inexistente", "feito" if ok else "NAO deu (chaves nao achadas)"))
    return ok


spigot(False)  # sobra de um boot anterior que nao terminou
if cenario in ("vigia_spigot", "vigia_script") and not spigot(True):
    sys.exit("nao consegui reduzir o prazo do vigia do Spigot na copia")
props = ["-Dhoshiestar.paralelo.teste=true"]
if cenario == "vazia":
    props.append("-Dlegacy.debugClassLoadingSave=true")
r.ligar(A, copia, props)
t0 = time.time()
cmds = P + "/bots.cmds"
logb = P + "/bots.log"
open(cmds, "w").close()
open(logb, "w").close()


def lido_desde(n):
    with open(cl, errors="replace") as f:
        f.seek(n)
        return f.read()


def pid():
    p = r.pids_da(copia)
    return p[0] if p else None


def esperar_saida(limite):
    fim = time.time() + limite
    while time.time() < fim:
        if not r.pids_da(copia):
            return True
        time.sleep(2)
    return False


def estado(rotulo):
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo estado")
    time.sleep(4)
    txt = lido_desde(n)
    r.log("estado (%s):" % rotulo)
    for l in txt.splitlines():
        if "Hoshiestar" in l or "paralelo" in l or "fase" in l or "guardas" in l or "  " in l:
            m = re.sub(r"^\[[0-9:]+\] \[[^\]]*\]: ", "", l)
            if any(k in m for k in ("modo efetivo", "ultimo tick", "fase paralela", "espera da thread", "pedidos delegados", "parada:",
                                    "(teste)", "guardas (", "invariantes", "paralelo, ultimo", "falhas na fase", "  fase:", "classificacao")):
                print("    " + (m[:6000] if "(teste)" in m else m[:900]), flush=True)
    return txt


def bots():
    time.sleep(max(0, 60 - (time.time() - t0)))
    for tentativa in range(4):
        open(logb, "w").close()
        subprocess.Popen([sys.executable, "-I", BOT, "--nomes", ",".join(n for n, _, _ in ILHAS), "--rota", "parado", "--tempo", "0",
                          "--cmds", cmds, "--log", logb, "--espera-entrada", "120", "--espaco", "3"],
                         stdout=open(P + "/bots.out", "a"), stderr=subprocess.STDOUT, start_new_session=True)
        fim = time.time() + 150
        while time.time() < fim and open(logb, errors="replace").read().count("join game") < len(ILHAS) \
                and "todos encerrados" not in open(logb, errors="replace").read():
            time.sleep(2)
        if open(logb, errors="replace").read().count("join game") == len(ILHAS):
            break
        with open(cmds, "a") as f:
            f.write("SAIR\n")
        time.sleep(15)
        open(cmds, "w").close()
        time.sleep(30)
    r.log("bots no jogo: %d" % open(logb, errors="replace").read().count("join game"))
    time.sleep(5)
    for n, x, z in ILHAS:
        r.cmd(copia, "gamemode 1 " + n)
    ok = 0
    for tent in range(10):
        for n, x, z in ILHAS:
            r.cmd(copia, "tp %s %d 6 %d" % (n, x, z))
        time.sleep(20)
        txt = open(logb, errors="replace").read()
        ok = 0
        for n, x, z in ILHAS:
            pos = re.findall(r"\[%s\] teleportado para (-?[\d.]+) " % n, txt)
            if pos and abs(float(pos[-1]) - x) < 10:
                ok += 1
        if ok == len(ILHAS):
            break
    r.log("bots nas ilhas: %d de %d" % (ok, len(ILHAS)))
    time.sleep(45)  # carga dos chunks em volta de cada bot e o aquecimento da fase


def esperar_lotes(limite=240):
    """Espera o 'estado' mostrar lotes no ultimo tick (a ilha elegivel esta na fase)."""
    fim = time.time() + limite
    while time.time() < fim:
        n = r.tamanho(cl)
        r.cmd(copia, "hoshie paralelo estado")
        time.sleep(4)
        m = re.search(r"paralelo, ultimo tick: lotes (\d+) com (\d+) tile", lido_desde(n))
        if m and int(m.group(1)) > 0:
            r.log("lotes na fase: %s lote(s), %s tile(s) no ultimo tick" % (m.group(1), m.group(2)))
            return True
        time.sleep(6)
    r.log("ERRO: nenhum lote na fase em %d s" % limite)
    return False


def sair_bots():
    with open(cmds, "a") as f:
        f.write("SAIR\n")


def fim(parou_sozinho):
    time.sleep(2)
    sair_bots()
    if parou_sozinho:
        ok = esperar_saida(420)
        r.log("a JVM saiu sozinha: %s" % ok)
        if not ok:
            r.log("AINDA LIGADA. NAO usei kill. Guardando dois thread dumps (CLAUDE.md).")
            for k in (1, 2):
                for p in r.pids_da(copia):
                    with open(P + "/threaddump-%s-%d-%d.txt" % (cenario, p, k), "w") as f:
                        subprocess.run(["jcmd", str(p), "Thread.print"], stdout=f, stderr=subprocess.STDOUT)
                time.sleep(10)
    else:
        ok = r.parar(copia, dumps_em=P)
    r.guardar(copia, saida)
    shutil.copyfile(cl, saida + "-console.log")
    cr = sorted(os.listdir(copia + "/crash-reports")) if os.path.isdir(copia + "/crash-reports") else []
    r.log("crash-reports na copia: %d%s" % (len(cr), (" (ultimo: " + cr[-1] + ")") if cr else ""))
    r.log("fim do cenario %s; parada limpa: %s" % (cenario, ok))


if cenario == "recusa":
    time.sleep(20)
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo estado")
    r.cmd(copia, "hoshie paralelo motivos")
    time.sleep(5)
    for l in lido_desde(n).splitlines():
        if "RECUSADO" in l or "exige parada" in l or "motivo" in l or "modo efetivo" in l:
            print("    " + re.sub(r"^\[[0-9:]+\] \[[^\]]*\]: ", "", l)[:400], flush=True)
    fim(False)
    sys.exit(0)

bots()

if cenario == "vazia":
    estado("antes do JFR")
    p = pid()
    j = subprocess.run(["jcmd", str(p), "JFR.start", "name=p6vazia", "settings=profile", "duration=300s", "filename=" + P + "/vazia.jfr"],
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)
    r.log("JFR: " + j.stdout.strip().replace("\n", " | ")[-200:])
    r.medir(copia, P + "/vazia-tps.txt", 15)  # 15 leituras de 'forge tps', 5 min
    time.sleep(15)
    estado("depois de 5 min")
    fim(False)
    sys.exit(0)

if not esperar_lotes():
    estado("sem lotes")
    r.cmd(copia, "hoshie paralelo motivos 12")
    time.sleep(4)
    fim(False)
    sys.exit(2)
estado("com lotes, antes da injecao")

if cenario == "violacao":
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar escrever")
    r.cmd(copia, "hoshie paralelo injetar carregar")
    r.log("injetar escrever + carregar pedidos")
    achou = r.esperar_texto(cl, "VIOLACAO na fase (pedido delegado)", desde=n, limite=120, passo=1)
    r.log("violacao no log: %s" % achou)
    fim(True)
elif cenario == "erro":
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar erro")
    r.log("injetar erro pedido")
    r.log("falha no log: %s" % r.esperar_texto(cl, "hoshie paralelo injetar erro: excecao de proposito", desde=n, limite=120, passo=1))
    fim(True)
elif cenario == "erro_serie":
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar erro_serie")
    r.log("injetar erro_serie pedido")
    r.log("excecao no log: %s" % r.esperar_texto(cl, "injetar erro_serie: excecao de proposito", desde=n, limite=120, passo=1))
    fim(True)
elif cenario == "dormir_stop":
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar dormir 20000")
    r.log("injetar dormir 20000 pedido")
    r.esperar_texto(cl, "injetar dormir: o tile", desde=n, limite=60, passo=1)
    ok = r.esperar_texto(cl, "acordou", desde=n, limite=60, passo=1)
    time.sleep(3)
    txt = lido_desde(n)
    horas = re.findall(r"^\[(\d\d:\d\d:\d\d)\].*\[paralelo\] barreira: fase \d+ esperando ha ([0-9.]+) s", txt, re.M)
    r.log("dormir 20000: acordou %s; despejos da barreira: %d -> %s" % (ok, len(horas), horas))
    estado("depois do dormir 20000")
    time.sleep(12 * 1)  # o sinal 'espera acima do aviso' fecha a fase por sinal_ticks (200 ticks = 10 s)
    esperar_lotes(120)
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar dormir 8000")
    r.esperar_texto(cl, "dorme 8000 ms", desde=n, limite=60, passo=0.5)
    r.cmd(copia, "stop")
    r.log("'stop' escrito no console com a fase rodando (o tile dorme 8 s)")
    fim(True)
elif cenario == "sigterm":
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar dormir 8000")
    r.esperar_texto(cl, "dorme 8000 ms", desde=n, limite=60, passo=0.5)
    p = pid()
    os.kill(p, signal.SIGTERM)
    r.log("KILL REGISTRADO: kill -TERM %d (caso (a) do CLAUDE.md: teste da parada por SIGTERM, com a fase rodando; copia de teste p6)" % p)
    fim(True)
elif cenario in ("sigterm_preso", "vigia_spigot"):
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar dormir 120000")
    r.esperar_texto(cl, "dorme 120000 ms", desde=n, limite=60, passo=0.5)
    if cenario == "sigterm_preso":
        p = pid()
        os.kill(p, signal.SIGTERM)
        r.log("KILL REGISTRADO: kill -TERM %d (caso (a) do CLAUDE.md: teste da parada por SIGTERM com um trabalhador preso; copia de teste p6)" % p)
    else:
        r.log("esperando o vigia do Spigot (prazo reduzido na copia) pedir a saida")
    fim(True)
    spigot(False)
elif cenario == "sigterm_delegado":
    # revisao do passo 6 (I2): a thread do servidor presa numa operacao delegada; o gancho desiste do laco e chama o stopServer
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar prender 150000")
    ok = r.esperar_texto(cl, "e fica presa 150000 ms", desde=n, limite=60, passo=0.5)
    t_inj = time.time()
    r.log("injetar prender 150000: operacao delegada presa na thread do servidor: %s" % ok)
    time.sleep(3)
    p = pid()
    os.kill(p, signal.SIGTERM)
    t_k = time.time()
    r.log("KILL REGISTRADO: kill -TERM %d (caso (a) do CLAUDE.md: teste da parada por SIGTERM com a thread do servidor presa numa operacao delegada; copia de teste p6c)" % p)
    saiu = esperar_saida(120)
    r.log("a JVM saiu sozinha: %s, %.0f s depois do SIGTERM e %.0f s depois da injecao (a operacao fica presa 150 s)" % (saiu, time.time() - t_k, time.time() - t_inj))
    if not saiu:
        for k in (1, 2):
            arq = P + "/threaddump-sigterm_delegado-%d.txt" % k
            with open(arq, "w") as f:
                subprocess.run(["jcmd", str(p), "Thread.print"], stdout=f, stderr=subprocess.STDOUT)
            time.sleep(10)
        r.log("AINDA LIGADA: dois thread dumps guardados; NAO usei kill -9")
    txt = lido_desde(n)
    for chave in ("parada do servidor com a fase rodando", "CONSERVACAO SUSPEITA", "operacao delegada que nao voltou", "Stopping server", "Saving players", "Saving worlds",
                  "passou porque a fase foi abortada", "a operacao delegada pedida por", "salvamento de parada"):
        hs = re.findall(r"^\[(\d\d:\d\d:\d\d)\][^\n]*" + re.escape(chave), txt, re.M)
        r.log("linhas com '%s': %d %s" % (chave, len(hs), hs[:6]))
    for l in txt.splitlines():
        if "CONSERVACAO SUSPEITA" in l or "operacao delegada que nao voltou" in l or l.startswith("  regiao ") or "[paralelo] parada:" in l:
            print("    " + l[:700], flush=True)
    fim(True)
elif cenario == "vigia_script":
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar dormir 150000")
    ok = r.esperar_texto(cl, "dorme 150000 ms", desde=n, limite=60, passo=0.5)
    t_inj = time.time()
    r.log("injetar dormir 150000: tile dormindo: %s; esperando o vigia do Spigot (o script de reinicio EXISTE)" % ok)
    viu = r.esperar_texto(cl, "The server has stopped responding", desde=n, limite=90, passo=0.5)
    t_v = time.time()
    r.log("vigia do Spigot disparou: %s (%.0f s depois da injecao)" % (viu, t_v - t_inj))
    tent = r.esperar_texto(cl, "Attempting to restart with", desde=n, limite=30, passo=0.5)
    r.log("RestartCommand: 'Attempting to restart with <script>' no log: %s" % tent)
    p = pid()
    for k, espera in ((1, 12), (2, 28)):
        time.sleep(espera)
        viva = bool(r.pids_da(copia))
        r.log("%.0f s depois do vigia: JVM viva: %s" % (time.time() - t_v, viva))
        if viva and p:
            arq = P + "/threaddump-vigia_script-%d.txt" % k
            with open(arq, "w") as f:
                subprocess.run(["jcmd", str(p), "Thread.print"], stdout=f, stderr=subprocess.STDOUT)
            txt = open(arq, errors="replace").read()
            m = re.search(r'"Spigot Watchdog Thread".*?\n\n', txt, re.S)
            r.log("thread do vigia no dump %d:" % k)
            print("    " + (m.group(0)[:2600] if m else "(nao achada)").replace("\n", "\n    "), flush=True)
    saiu = esperar_saida(300)
    r.log("a JVM saiu sozinha: %s, %.0f s depois do vigia e %.0f s depois da injecao (o tile dorme 150 s)" % (saiu, time.time() - t_v, time.time() - t_inj))
    txt = lido_desde(n)
    for chave in ('portao: thread "Spigot Watchdog Thread" esperando', "acordou", "parada do servidor com a fase rodando", "CONSERVACAO SUSPEITA", "ja tinha sido chamada",
                  "Stopping server", "lost connection", "passou porque", "esperou a barreira"):
        hs = re.findall(r"^\[(\d\d:\d\d:\d\d)\][^\n]*" + re.escape(chave), txt, re.M)
        r.log("linhas com '%s': %d %s" % (chave, len(hs), hs[:8]))
    fim(True)
    spigot(False)
else:
    sys.exit("cenario desconhecido: " + cenario)
