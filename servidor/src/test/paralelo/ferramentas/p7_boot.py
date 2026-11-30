#!/usr/bin/env python3
"""Hoshiestar - passo 7 do Degrau B (onda 1 em modo paralelo): um boot de teste por cenario, na copia nova
(degrauB/p7/copia), a partir do mundo base com varias regioes elegiveis (p7_prep.py). A base nunca e alterada: o mundo e
copiado para a copia a cada boot. 8 bots parados (um por sitio) mantem as regioes carregadas. Nunca imprime config da
copia. SIGTERM (kill -TERM) so nos cenarios que testam a parada por SIGTERM: caso (a) do CLAUDE.md; cada uso e impresso
com 'KILL REGISTRADO'.

Uso: p7_boot.py <cenario> --saida <mundo-saida> [--base <mundo>] [--threads N] [--modo M] [--ticks T] [--rotulo R]

  desligado | sombra | sombra_ordenada | paralelo   (teste 1) boot congelado no tick base+T (--ticks, padrao 8000); a
                saida e o mundo congelado. Para 'paralelo', --threads 1 a 4. Antes de congelar guarda o estado.
  vazia         fase vazia (classes vazio): contadores, custo (JFR 5 min), dump das classes finais (-Dlegacy.debugClassLoadingSave)
  estresse      --threads N: 5 repeticoes de um ciclo (bots andando, tp, quebra e reposicao de baus) com a fase rodando;
                contadores do teste 4 no fim de cada repeticao; no fim, JFR de 60 s com a espera de teste de 20 ms por regiao
                para medir lotes em paralelo de verdade
  bordas        teste 3: andarilhos entre os sitios, baus quebrados e repostos, regioes entrando e saindo de corte, 15 min
  violacao      injetar escrever + carregar (parada limpa)            erro | erro_serie | quebrar | dormir_stop
  rebaixar      ao_violar e ao_falhar = rebaixar: escrever e depois erro; o servidor segue e para com 'stop'
  sigterm       SIGTERM normal com a fase rodando (injetar dormir 8000)
  sigterm_preso espera_laco_segundos 5, dormir 120000 e SIGTERM        sigterm_delegado  (injetar prender)
  vigia_spigot  vigia do Spigot sem script    vigia_script  vigia do Spigot COM script de reinicio e bots online (I1)
  recusa        modo paralelo com parada.ligado: false (recusa no boot)
  religar       parte do mundo dado em --base, modo paralelo, 3 min, stop (prova que o mundo religa)
"""
import argparse
import os
import re
import shutil
import signal
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import p7lib as L  # noqa: E402
import b_monta_paralelo as monta  # noqa: E402

r = L.r
sites = L.sites
P = L.P
copia = L.COPIA
cl = copia + "/console.log"

ap = argparse.ArgumentParser()
ap.add_argument("cenario")
ap.add_argument("--base", default=P + "/mundo-base")
ap.add_argument("--saida", required=True)
ap.add_argument("--threads", type=int, default=3)
ap.add_argument("--ticks", type=int, default=8000)
ap.add_argument("--rotulo", default=None)
ap.add_argument("--minutos", type=float, default=0)
a = ap.parse_args()
cenario = a.cenario
saida = os.path.abspath(a.saida)
base = os.path.abspath(a.base)
rot = a.rotulo or cenario
logdir = L.SAIDA + "/logs-" + rot
os.makedirs(logdir, exist_ok=True)
MODOS = ("desligado", "sombra", "sombra_ordenada", "paralelo")


def bot_pos():
    return sites.bot_posicoes()      # o MESMO lugar do preparo (p7_prep.py) e da simulacao (p7_janela.py)


def config():
    kw = dict(modo="paralelo", classes="mesa,bau,bau_ender", threads=a.threads, parada=True, aquecimento=100, sinal=200)
    if cenario == "desligado":
        kw["paralelo"] = False
    elif cenario in ("sombra", "sombra_ordenada"):
        kw["modo"] = cenario
    elif cenario == "vazia":
        kw["classes"] = ""
    elif cenario == "recusa":
        kw["parada"] = False
    elif cenario in ("sigterm_preso", "sigterm_delegado"):
        kw["extra_parada"] = "  espera_laco_segundos: 5\n"
    elif cenario == "rebaixar_erro":
        kw["ao_falhar"] = "rebaixar"
    elif cenario == "rebaixar":
        kw["ao_falhar"] = "rebaixar"
        kw["ao_violar"] = "rebaixar"
    return L.yml(**kw)


def spigot(vigia):
    """Prazo do vigia do Spigot na copia (so vigia_*). O original e guardado e devolvido no fim. Nao imprime valores."""
    p = copia + "/spigot.yml"
    guardado = L.SAIDA + "/spigot.yml.antes-do-vigia"
    if not vigia:
        if os.path.isfile(guardado):
            shutil.copyfile(guardado, p)
            os.remove(guardado)
            r.log("spigot.yml da copia: devolvido ao que era")
        return True
    if not os.path.isfile(p):
        r.log("spigot.yml da copia nao existe")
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
    r.log("spigot.yml da copia: prazo do vigia reduzido, reinicio ligado e script %s: %s" % (
        "EXISTENTE (./reinicio-da-sonda.sh, so faz exit 0)" if cenario == "vigia_script" else "inexistente", "feito" if ok else "NAO deu"))
    return ok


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


def fim(parou_sozinho, extra_tempo=420):
    time.sleep(2)
    bots.sair()
    if walk is not None:
        walk.sair()
    if parou_sozinho:
        ok = esperar_saida(extra_tempo)
        r.log("a JVM saiu sozinha: %s" % ok)
        if not ok:
            r.log("AINDA LIGADA. NAO usei kill. Guardando dois thread dumps (CLAUDE.md).")
            for k in (1, 2):
                for p in r.pids_da(copia):
                    with open(logdir + "/threaddump-%d-%d.txt" % (p, k), "w") as f:
                        subprocess.run(["jcmd", str(p), "Thread.print"], stdout=f, stderr=subprocess.STDOUT)
                time.sleep(10)
    else:
        ok = r.parar(copia, dumps_em=logdir)
    r.guardar(copia, saida)
    shutil.copyfile(cl, saida + "-console.log")
    cr = sorted(os.listdir(copia + "/crash-reports")) if os.path.isdir(copia + "/crash-reports") else []
    r.log("crash-reports na copia: %d%s" % (len(cr), (" (ultimo: " + cr[-1] + ")") if cr else ""))
    r.log("fim do cenario %s; parada limpa: %s" % (cenario, ok))
    return ok


def estado_curto(rotulo, d=None):
    t, d2 = L.estado(copia)
    r.log("estado (%s):" % rotulo)
    L.mostrar(t)
    return t, d2


def zeros(d):
    """Contadores do teste 4 que tem de dar 0 (so os que o 'estado' mostra)."""
    chaves = ["guardas_ilegal", "delegados", "portao", "portao_monitor", "es_chunks", "falhas", "invariantes", "emergencias",
              "descartados", "despejos", "mortas", "abortadas", "sujos_fase"]
    return {k: d.get(k) for k in chaves}


# ---------------------------------------------------------------- preparo e boot
if cenario != "religar" and cenario not in MODOS and cenario not in (
        "vazia", "estresse", "bordas", "violacao", "erro", "erro_serie", "quebrar", "dormir_stop", "rebaixar", "sigterm",
        "sigterm_preso", "sigterm_delegado", "vigia_spigot", "vigia_script", "recusa", "diag", "rebaixar_erro"):
    sys.exit("cenario desconhecido: " + cenario)

L.preparar_copia(base, config(), view=L.VIEW)
spigot(False)
if cenario in ("vigia_spigot", "vigia_script") and not spigot(True):
    sys.exit("nao consegui reduzir o prazo do vigia do Spigot na copia")
# spigot(False/True) mexe no spigot.yml (devolve o guardado): reaplica e confere a distancia de visao DEPOIS dele
L.fixar_visao(copia, L.VIEW)
if not L.conferir_visao_arquivo(copia, L.VIEW):
    sys.exit("ERRO: a distancia de visao da copia nao e a fixada (arquivos)")
props = ["-Dhoshiestar.paralelo.teste=true"]
if cenario in ("estresse", "bordas"):
    props.append("-Dhoshiestar.orcamento.teste=true")   # hoshie regioes teste <x z> <ms>: espera de teste por regiao
if cenario == "vazia":
    props.append("-Dlegacy.debugClassLoadingSave=true")
t_base = monta.ler_level_dat(os.path.join(base, "level.dat")).get("Time", 0)
sha = r.ligar(L.A, copia, props)
t0 = time.time()
r.log("cenario %s, rotulo %s, threads %d, jar sha256 %s, mundo base %s (Time %s)" % (cenario, rot, a.threads, sha, os.path.basename(base), t_base))
bots = L.Bots(copia, logdir, bot_pos())
walk = None

if cenario == "recusa":
    time.sleep(20)
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo estado")
    r.cmd(copia, "hoshie paralelo motivos")
    time.sleep(5)
    for l in L.lido_desde(cl, n).splitlines():
        if "RECUSADO" in l or "exige parada" in l or "motivo" in l or "modo efetivo" in l:
            print("    " + re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l)[:400], flush=True)
    fim(False)
    sys.exit(0)

if not L.conferir_visao_arquivo(copia, L.VIEW):      # depois do 'Done': o servidor pode ter reescrito o spigot.yml
    r.log("ERRO: a distancia de visao da copia nao e a fixada (arquivos, depois de subir)")
ok_bots = bots.entrar(t0, 60)
ok_tp = bots.teleportar()
time.sleep(45)   # carga dos chunks em volta de cada bot e o aquecimento da fase
if not L.conferir_visao_jogo(copia, L.VIEW):
    r.log("ERRO: o jogo nao mostra a distancia de visao fixada (chunks por regiao acima)")

if cenario == "diag":
    time.sleep(60)
    for c in ["hoshie regioes"] + ["hoshie regioes %d" % i for i in range(1, 9)] + ["hoshie paralelo motivos 30"]:
        n = r.tamanho(cl)
        r.cmd(copia, c)
        time.sleep(5)
        print("  >> " + c)
        for l in L.lido_desde(cl, n).splitlines():
            if "MatterOverdrive" not in l:
                print("    " + re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l)[:300], flush=True)
    fim(False)
    sys.exit(0)

if cenario == "desligado":
    t, d = estado_curto("desligado")
    # para o desligado, a prova de que o mundo tem regioes e o 'forge tps'; o paralelo nao existe
elif cenario in ("sombra", "sombra_ordenada", "paralelo") and False:
    pass

PROVA = {}


def prova_regioes(rotulo):
    ok, d = L.esperar_lotes(copia, 4, 300) if cenario not in ("desligado", "sombra", "sombra_ordenada", "vazia") else (True, L.estado(copia)[1])
    t, d = estado_curto(rotulo)
    PROVA.update(d)
    return ok, d


# ---------------------------------------------------------------- cenarios
if cenario in MODOS:
    alvo = t_base + a.ticks
    # sem esperar lotes antes: o tick pedido tem de estar no futuro (a espera por lotes ja custou um boot, o O de 14h)
    t, d = estado_curto("antes de congelar")
    r.log("regioes elegiveis %s de %s com tile; lotes no ultimo tick %s; modo %s" % (d.get("elegiveis"), d.get("com_tile"), d.get("lotes"), d.get("modo")))
    ult = r.tamanho(cl)
    txt = r.resposta(copia, "hoshie paralelo congelar %d" % alvo, 5)
    for l in [l for l in txt.splitlines() if "congelar" in l.lower()][-2:]:
        r.log("resposta: " + re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l)[:200])
    # estado a cada 60 s ate congelar (guarda o ultimo antes de congelar)
    ultimo = d
    fimj = time.time() + max(300, a.ticks // 10 + 400)
    n = r.tamanho(cl)
    while time.time() < fimj:
        if r.esperar_texto(cl, "mundos congelados no tick", desde=n, limite=45, passo=3):
            break
        t, dd = L.estado(copia, 3)
        if dd:
            ultimo = dd
        print("    [%s] elegiveis %s lotes %s soma_lotes %s ticks_com_lotes %s guardas_ilegal %s delegados %s" % (
            time.strftime("%H:%M:%S"), dd.get("elegiveis"), dd.get("lotes"), dd.get("soma_lotes"), dd.get("ticks_com_lotes"),
            dd.get("guardas_ilegal"), dd.get("delegados")), flush=True)
    for l in L.lido_desde(cl, n).splitlines():
        if "mundos congelados no tick" in l:
            r.log(re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l)[:200])
    t, dd = estado_curto("depois de congelar")
    if dd:
        ultimo = dd
    r.log("RESUMO %s: elegiveis %s lotes_ultimo_tick %s soma_lotes %s ticks_com_lotes %s media_lotes_por_tick %s zeros %s" % (
        rot, ultimo.get("elegiveis"), ultimo.get("lotes"), ultimo.get("soma_lotes"), ultimo.get("ticks_com_lotes"),
        ("%.2f" % (ultimo["soma_lotes"] / float(ultimo["ticks_com_lotes"]))) if ultimo.get("ticks_com_lotes") else None, zeros(ultimo)))
    time.sleep(15)   # deixa a fila de gravacao dos chunks andar
    fim(False)
    sys.exit(0)

if cenario == "religar":
    ok_l, d = prova_regioes("religar")
    time.sleep(120)
    estado_curto("religar, 2 min depois")
    for c in ("hoshie regioes", "hoshie paralelo motivos 30"):
        n = r.tamanho(cl)
        r.cmd(copia, c)
        time.sleep(6)
        print("  >> " + c)
        for l in L.lido_desde(cl, n).splitlines():
            print("    " + re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l)[:400], flush=True)
    fim(False)
    sys.exit(0)

if cenario == "vazia":
    estado_curto("antes do JFR")
    p = pid()
    j = subprocess.run(["jcmd", str(p), "JFR.start", "name=p7vazia", "settings=profile", "duration=300s", "filename=" + logdir + "/vazia.jfr"],
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)
    r.log("JFR: " + j.stdout.strip().replace("\n", " | ")[-200:])
    r.medir(copia, logdir + "/vazia-tps.txt", 15)
    time.sleep(15)
    estado_curto("depois de 5 min")
    fim(False)
    sys.exit(0)

ok_l, d0 = prova_regioes("com lotes, antes da injecao / do ciclo")
if not ok_l:
    estado_curto("sem lotes")
    r.cmd(copia, "hoshie paralelo motivos 12")
    time.sleep(4)
    fim(False)
    sys.exit(2)


def regioes_teste(ms):
    """Espera de teste do orcamento em cada regiao (um ponto por sitio; E1/E2 sao a mesma regiao: dois pedidos, mesmo efeito)."""
    for s in sites.SITIOS:
        r.cmd(copia, "hoshie regioes teste %d %d %s" % (s[1], s[2], ms))
    time.sleep(3)


def quebra_e_repoe(k):
    """Re-poe (mode replace) o bau simples de uma mini-base: o tile antigo sai sem derrubar item e entra um igual."""
    cs = []
    for (i, nome, ox, oz) in sites.todas()[k::7][:4]:
        cs.append("setblock %d %d %d minecraft:chest 3 replace %s" % (ox + 1, 4, oz + 1, monta.itens(("cobblestone", i % 64 + 1), ("iron_ingot", 7), ("diamond", i % 5 + 1))))
    for c in cs:
        r.cmd(copia, c)


ANDARILHOS = [(100, 128), (-1900, 128), (-100, 1664), (-300, -1408), (900, 700), (-900, -700), (2200, 128), (300, 300)]


def andarilhos(n, velocidade=30, tamanho=1800):
    """n bots que andam em linha (eixo X), comecando perto do spawn ou entre os sitios; cada um leva o raio de visao junto."""
    w = L.Bots(copia, logdir + "-walk", [("Andarilho%d" % (i + 1), x, z) for i, (x, z) in enumerate(ANDARILHOS[:n])], rota="linha", tamanho=tamanho, tempo=0)
    os.makedirs(logdir + "-walk", exist_ok=True)
    for x in (w.log, w.cmds):
        open(x, "w").close()
    nova = [sys.executable, "-I", L.BOT, "--nomes", ",".join(q[0] for q in w.nomes_pos), "--rota", "linha", "--tamanho", str(tamanho), "--velocidade", str(velocidade),
            "--tempo", "0", "--cmds", w.cmds, "--log", w.log, "--espera-entrada", "150", "--espaco", "3", "--visao", "4", "--seguir-tp"]
    subprocess.Popen(nova, stdout=open(w.out, "a"), stderr=subprocess.STDOUT, start_new_session=True)
    fimj = time.time() + 200
    while time.time() < fimj and w.lido().count("join game") < n:
        time.sleep(2)
    r.log("andarilhos no jogo: %d de %d" % (w.lido().count("join game"), n))
    for q in w.nomes_pos:
        r.cmd(copia, "gamemode 1 " + q[0])
    time.sleep(2)
    for q in w.nomes_pos:
        r.cmd(copia, "tp %s %d 6 %d" % (q[0], q[1], q[2]))
    return w


if cenario == "estresse":
    walk = andarilhos(4)
    d_ant = d0
    resumo = []
    for rep in range(1, 6):
        r.log("repeticao %d de 5 (threads %d)" % (rep, a.threads))
        for k in range(6):
            quebra_e_repoe((rep + k) % 7)
            time.sleep(10)
        t, d = estado_curto("repeticao %d" % rep)
        dl = (d.get("soma_lotes", 0) - d_ant.get("soma_lotes", 0), d.get("ticks_com_lotes", 0) - d_ant.get("ticks_com_lotes", 0))
        r.log("repeticao %d: lotes na janela %d em %d ticks (media %.2f por tick); zeros %s" % (rep, dl[0], dl[1], dl[0] / float(dl[1] or 1), zeros(d)))
        resumo.append((rep, dl, zeros(d)))
        d_ant = d
    # janela JFR com espera de teste 20 ms por regiao
    p = pid()
    regioes_teste(20)
    j = subprocess.run(["jcmd", str(p), "JFR.start", "name=p7sim", "settings=profile", "duration=90s", "filename=" + logdir + "/simult.jfr"],
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)
    r.log("JFR da janela com espera de teste de 20 ms por regiao: " + j.stdout.strip().replace("\n", " | ")[-160:])
    t, dA = L.estado(copia)
    time.sleep(80)
    t, dB = estado_curto("depois da janela com espera de teste")
    regioes_teste(0)
    time.sleep(15)
    r.log("janela de teste: fase %.2f ms por tick com lotes (lotes %.2f ms); lotes na janela %d em %d ticks" % (
        dB.get("fase_ms", -1), dB.get("lotes_ms", -1), dB.get("soma_lotes", 0) - dA.get("soma_lotes", 0), dB.get("ticks_com_lotes", 0) - dA.get("ticks_com_lotes", 0)))
    t, dF = estado_curto("final")
    r.log("RESUMO estresse threads %d: zeros finais %s" % (a.threads, zeros(dF)))
    walk.sair()
    fim(False)
    sys.exit(0)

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
elif cenario == "quebrar":
    n = r.tamanho(cl)
    kq = int(os.environ.get("P7_QUEBRAR_K", "0"))   # mini-base cujo bau simples e quebrado (0 = a do passo 7; em mundo que ja passou pelo caso B do 7b, o 0 nao tem mais bau: use 1)
    x, y, z = sites.todas()[kq][2] + 1, 4, sites.todas()[kq][3] + 1
    r.cmd(copia, "hoshie paralelo injetar quebrar %d %d %d" % (x, y, z))
    r.log("injetar quebrar pedido (bau simples da mini-base %d, %s)" % (kq, sites.todas()[kq][1]))
    ok = r.esperar_texto(cl, "reconferencia", desde=n, limite=60, passo=1)
    time.sleep(5)
    for l in L.lido_desde(cl, n).splitlines():
        if "quebrar" in l.lower() or "reconferencia" in l.lower() or "lote sujo" in l.lower():
            print("    " + re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l)[:300], flush=True)
    estado_curto("depois do quebrar")
    time.sleep(20)
    estado_curto("20 s depois")
    fim(False)
elif cenario == "dormir_stop":
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar dormir 20000")
    r.log("injetar dormir 20000 pedido")
    r.esperar_texto(cl, "injetar dormir: o tile", desde=n, limite=60, passo=1)
    ok = r.esperar_texto(cl, "acordou", desde=n, limite=60, passo=1)
    time.sleep(3)
    txt = L.lido_desde(cl, n)
    horas = re.findall(r"^\[(\d\d:\d\d:\d\d)\].*\[paralelo\] barreira: fase \d+ esperando ha ([0-9.]+) s", txt, re.M)
    r.log("dormir 20000: acordou %s; despejos da barreira: %d -> %s" % (ok, len(horas), horas))
    estado_curto("depois do dormir 20000")
    time.sleep(12)
    L.esperar_lotes(copia, 1, 120)
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar dormir 8000")
    r.esperar_texto(cl, "dorme 8000 ms", desde=n, limite=60, passo=0.5)
    r.cmd(copia, "stop")
    r.log("'stop' escrito no console com a fase rodando (o tile dorme 8 s)")
    fim(True)
elif cenario == "rebaixar":
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar escrever")
    r.log("injetar escrever pedido (ao_violar rebaixar)")
    r.esperar_texto(cl, "VIOLACAO na fase (pedido delegado)", desde=n, limite=120, passo=1)
    time.sleep(10)
    t, d = estado_curto("depois da violacao com rebaixar")
    for l in L.lido_desde(cl, n).splitlines():
        if "rebaix" in l.lower() or "VIOLACAO" in l:
            print("    " + re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l)[:300], flush=True)
    r.log("JVM viva depois da violacao: %s" % bool(r.pids_da(copia)))
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar erro")
    r.log("injetar erro pedido (ao_falhar rebaixar)")
    time.sleep(40)
    for l in L.lido_desde(cl, n).splitlines():
        if "rebaix" in l.lower() or "excecao de proposito" in l:
            print("    " + re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l)[:300], flush=True)
    r.log("JVM viva depois do erro: %s" % bool(r.pids_da(copia)))
    estado_curto("depois do erro com rebaixar")
    fim(False)
elif cenario == "rebaixar_erro":
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar erro")
    r.log("injetar erro pedido (ao_falhar rebaixar, ao_violar padrao)")
    r.esperar_texto(cl, "excecao de proposito", desde=n, limite=60, passo=1)
    time.sleep(30)
    for l in L.lido_desde(cl, n).splitlines():
        if "rebaix" in l.lower() or "excecao de proposito" in l:
            print("    " + re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l)[:300], flush=True)
    r.log("JVM viva depois do erro com rebaixar: %s" % bool(r.pids_da(copia)))
    t, d = estado_curto("depois do erro com rebaixar")
    time.sleep(20)
    t, d2 = estado_curto("20 s depois")
    fim(False)
elif cenario == "sigterm":
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar dormir 8000")
    r.esperar_texto(cl, "dorme 8000 ms", desde=n, limite=60, passo=0.5)
    p = pid()
    os.kill(p, signal.SIGTERM)
    r.log("KILL REGISTRADO: kill -TERM %d (caso (a) do CLAUDE.md: teste da parada por SIGTERM, com a fase rodando; copia de teste p7)" % p)
    fim(True)
elif cenario in ("sigterm_preso", "vigia_spigot"):
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar dormir 120000")
    r.esperar_texto(cl, "dorme 120000 ms", desde=n, limite=60, passo=0.5)
    if cenario == "sigterm_preso":
        p = pid()
        os.kill(p, signal.SIGTERM)
        r.log("KILL REGISTRADO: kill -TERM %d (caso (a) do CLAUDE.md: SIGTERM com a fase rodando e um trabalhador preso, espera_laco_segundos menor que o sono; copia de teste p7)" % p)
    else:
        r.log("esperando o vigia do Spigot (prazo reduzido na copia, sem script de reinicio) pedir a saida")
    txt0 = n
    fim(True)
    for chave in ("CONSERVACAO SUSPEITA", "parada do servidor com a fase rodando", "The server has stopped responding", "passou porque"):
        hs = r.horas_das_linhas(L.lido_desde(cl, txt0), chave)
        r.log("linhas com '%s': %d %s" % (chave, len(hs), hs[:6]))
    spigot(False)
elif cenario == "sigterm_delegado":
    n = r.tamanho(cl)
    r.cmd(copia, "hoshie paralelo injetar prender 150000")
    ok = r.esperar_texto(cl, "e fica presa 150000 ms", desde=n, limite=60, passo=0.5)
    t_inj = time.time()
    r.log("injetar prender 150000: operacao delegada presa na thread do servidor: %s" % ok)
    time.sleep(3)
    p = pid()
    os.kill(p, signal.SIGTERM)
    t_k = time.time()
    r.log("KILL REGISTRADO: kill -TERM %d (caso (a) do CLAUDE.md: SIGTERM com a thread do servidor presa numa operacao delegada; copia de teste p7)" % p)
    saiu = esperar_saida(120)
    r.log("a JVM saiu sozinha: %s, %.0f s depois do SIGTERM e %.0f s depois da injecao" % (saiu, time.time() - t_k, time.time() - t_inj))
    if not saiu:
        for k in (1, 2):
            with open(logdir + "/threaddump-%d.txt" % k, "w") as f:
                subprocess.run(["jcmd", str(p), "Thread.print"], stdout=f, stderr=subprocess.STDOUT)
            time.sleep(10)
        r.log("AINDA LIGADA: dois thread dumps guardados; NAO usei kill -9")
    txt = L.lido_desde(cl, n)
    for chave in ("parada do servidor com a fase rodando", "CONSERVACAO SUSPEITA", "operacao delegada que nao voltou", "Stopping server", "Saving worlds", "passou porque"):
        hs = r.horas_das_linhas(txt, chave)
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
    r.log("injetar dormir 150000: tile dormindo: %s; esperando o vigia do Spigot (script de reinicio EXISTE, %d bots online)" % (ok, len(bots.nomes_pos)))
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
            arq = logdir + "/threaddump-vigia_script-%d.txt" % k
            with open(arq, "w") as f:
                subprocess.run(["jcmd", str(p), "Thread.print"], stdout=f, stderr=subprocess.STDOUT)
            txt = open(arq, errors="replace").read()
            m = re.search(r'"Spigot Watchdog Thread".*?\n\n', txt, re.S)
            r.log("thread do vigia no dump %d:" % k)
            print("    " + (m.group(0)[:2600] if m else "(nao achada)").replace("\n", "\n    "), flush=True)
    saiu = esperar_saida(300)
    r.log("a JVM saiu sozinha: %s, %.0f s depois do vigia e %.0f s depois da injecao (o tile dorme 150 s)" % (saiu, time.time() - t_v, time.time() - t_inj))
    txt = L.lido_desde(cl, n)
    for chave in ('portao: thread "Spigot Watchdog Thread" esperando', "acordou", "parada do servidor com a fase rodando", "CONSERVACAO SUSPEITA",
                  "ja tinha sido chamada", "Stopping server", "lost connection", "passou porque", "esperou a barreira"):
        hs = r.horas_das_linhas(txt, chave)
        r.log("linhas com '%s': %d %s" % (chave, len(hs), hs[:8]))
    fim(True)
    spigot(False)
elif cenario == "bordas":
    exec(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "p7_bordas.py")).read())
else:
    sys.exit("cenario desconhecido: " + cenario)
