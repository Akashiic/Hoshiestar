#!/usr/bin/env python3
"""Hoshiestar - passo 7 (7b): prova, num servidor de teste real (copia, 127.0.0.1, offline), que o MODO BAU do
tools/bot_anda.py funciona de ponta a ponta: o bot (em criativo, dado pelo console) clica com o botao direito num bau,
a janela abre, ele espera N ticks, fecha e quebra o bau. O resultado vem do que o SERVIDOR devolveu (a linha 'BAU ok' do
bot nasce do S2D e do S23, nao de ter enviado) e e conferido de novo pelo console (`testforblock`).

  p7_bau.py [--base <mundo>] [--ticks N] [--sitio ParE1] [--modo paralelo|sombra] [--rotulo bau]

Poe UM bot no lugar de p7_sites.bot_pos do sitio, cria com `setblock` um bau de teste a 2 blocos dele (em y = 6, no ar, fora de
qualquer mini-base), roda o ciclo e para a copia com 'stop'. O mundo NAO e guardado (a base nao e tocada). Nao imprime config.
rc 0 = 'BAU ok' + bau virou ar no console; rc 2 = falhou (o motivo sai no log).
"""
import argparse
import os
import re
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import p7lib as L  # noqa: E402

r = L.r
sites = L.sites
COPIA = L.COPIA
cl = COPIA + "/console.log"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default=L.SAIDA + "/mundo-base-7b")
    ap.add_argument("--ticks", type=int, default=40)
    ap.add_argument("--sitio", default="ParE1")
    ap.add_argument("--modo", default="paralelo", choices=("paralelo", "sombra"))
    ap.add_argument("--rotulo", default="bau")
    ap.add_argument("--jfr-excecoes", action="store_true", help="grava as excecoes lancadas na JVM (JFR) para achar a pilha de um erro que o jogo so resume em uma linha")
    a = ap.parse_args()
    sitio = next((s for s in sites.SITIOS if s[0] == a.sitio), None)
    if not sitio:
        sys.exit("sitio desconhecido: " + a.sitio)
    nome, bx, bz = sites.bot_pos(sitio)
    cx, cy, cz = bx + 2, 6, bz
    logdir = L.SAIDA + "/logs-" + a.rotulo
    os.makedirs(logdir, exist_ok=True)
    L.preparar_copia(a.base, L.yml(modo=a.modo, aquecimento=100, sinal=200), view=L.VIEW)
    sha = r.ligar(L.A, COPIA, ["-Dhoshiestar.paralelo.teste=true"])
    t0 = time.time()
    r.log("p7_bau: base %s, modo %s, sitio %s, bot %s em %d,%d, bau de teste em %d,%d,%d, %d ticks; jar sha256 %s" % (
        os.path.basename(a.base), a.modo, nome, nome, bx, bz, cx, cy, cz, a.ticks, sha[:16]))
    rc = 2
    bots = L.Bots(COPIA, logdir, [(nome, bx, bz)])
    try:
        if not L.conferir_visao_arquivo(COPIA, L.VIEW):
            raise RuntimeError("distancia de visao da copia diferente da fixada")
        time.sleep(20)
        r.regras(COPIA)
        pid = (r.pids_da(COPIA) or [None])[0]
        jfr = logdir + "/excecoes.jfr"
        if a.jfr_excecoes and pid:
            j = subprocess.run(["jcmd", str(pid), "JFR.start", "name=p7bau", "jdk.JavaExceptionThrow#enabled=true", "jdk.JavaExceptionThrow#stackTrace=true",
                                "maxsize=200M", "filename=" + jfr], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)
            r.log("JFR de excecoes: " + j.stdout.strip().replace("\n", " | ")[-160:])
        if not bots.entrar(t0, 30) or not bots.teleportar():
            raise RuntimeError("o bot nao entrou ou nao chegou ao lugar")
        time.sleep(15)
        n = r.tamanho(cl)
        r.cmd(COPIA, "setblock %d %d %d minecraft:chest 0 replace" % (cx, cy, cz))
        r.cmd(COPIA, "testforblock %d %d %d minecraft:chest" % (cx, cy, cz))
        time.sleep(6)
        txt = L.lido_desde(cl, n)
        if "Successfully found the block" not in txt:
            raise RuntimeError("o bau de teste nao foi criado (setblock/testforblock): " + " | ".join(
                re.sub(r"^.*?\]: ", "", l)[:100] for l in txt.splitlines() if "block" in l.lower())[:300])
        r.log("bau de teste criado e conferido em %d,%d,%d" % (cx, cy, cz))
        antes = len(bots.lido())
        with open(bots.cmds, "a") as f:
            f.write("BAU %s %d %d %d %d\n" % (nome, cx, cy, cz, a.ticks))
        r.log("linha enviada ao bot: BAU %s %d %d %d %d" % (nome, cx, cy, cz, a.ticks))
        fim = time.time() + 90
        linhas = []
        while time.time() < fim:
            linhas = [l for l in bots.lido()[antes:].splitlines() if "BAU" in l]
            if any("BAU ok" in l or "BAU FALHA" in l for l in linhas):
                break
            time.sleep(1)
        for l in linhas:
            print("    " + l, flush=True)
        ok_bot = any("BAU ok" in l for l in linhas)
        if a.jfr_excecoes and pid:
            subprocess.run(["jcmd", str(pid), "JFR.dump", "name=p7bau", "filename=" + jfr], stdout=subprocess.DEVNULL, stderr=subprocess.STDOUT)
            r.log("JFR de excecoes gravado em %s" % jfr)
        n = r.tamanho(cl)
        r.cmd(COPIA, "testforblock %d %d %d minecraft:air" % (cx, cy, cz))
        time.sleep(5)
        ar = "Successfully found the block" in L.lido_desde(cl, n)
        r.log("bot diz BAU ok: %s; console diz que o lugar do bau e ar: %s" % (ok_bot, ar))
        t, d = L.estado(COPIA)
        L.mostrar(t, ("guardas (", "falhas na fase", "pedidos delegados", "ultimo tick"))
        rc = 0 if ok_bot and ar else 2
    except Exception as e:  # noqa: BLE001
        r.log("ERRO: %s" % e)
    finally:
        bots.sair()
        time.sleep(3)
        r.parar(COPIA, dumps_em=logdir)
        import shutil
        shutil.copyfile(cl, L.SAIDA + "/%s-console.log" % a.rotulo)
    r.log("p7_bau: rc %d" % rc)
    return rc


if __name__ == "__main__":
    sys.exit(main())
