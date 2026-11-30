#!/usr/bin/env python3
"""Continuacao do boot principal 'main' que parou por um erro de formatacao do MEU roteiro (nao do servidor), no comeco do caso B:
o servidor e os bots seguem ligados; este script retoma do caso B e faz o resto (contadores, foto final, stop, mundo guardado)."""
import os, sys, time
# Uso: p7b_main_cont.py --base <mundo-base> --saida <mundo-saida> [--rotulo main] [--saida-geral <pasta>]   (os mesmos argumentos do p7b_main.py main)
sys.argv = [sys.argv[0], "main"] + sys.argv[1:]
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import p7b_main as M
r = M.r
bots = M.L.Bots(M.copia, M.logdir, M.sites.bot_posicoes())
regs, resumo = M.regioes()
ctl = M.id_regiao(regs, M.AX, M.AZ)
ge = M.id_regiao(regs, *M.PONTO["ParE1"])
M.FT.ids_contar = [g["id"] for g in (ctl, ge) if g]
M.FT.n = 6
M.FT.ultimo = time.time()
r.log("CONTINUACAO do main (o servidor nao foi reiniciado): retomando no caso B")
M.caso_b(bots)
M.esperar(60)
d, z = M.contadores("antes de parar")
M.FT.tirar("final", manter=True)
regs, resumo = M.regioes()
r.log("regioes no fim: %s" % resumo)
r.cmd(M.copia, "hoshie paralelo motivos 12")
time.sleep(4)
import os, json
saida = os.path.abspath(M.a.saida)
ok = M.fim_boot(bots, saida)
res = M.FT.contar(saida)
res.update(rot="mundo-guardado", livro=None, quando=time.strftime("%H:%M:%S"))
open(M.JSONL, "a").write(json.dumps(res) + "\n")
r.log("mundo guardado %s: controle itens=%d energia_nbt=%.1f; itens em tiles nos sitios=%d (chao %d)" % (
    os.path.basename(saida), res["ctl_itens"], res["ctl_energia"], res["sitios_tiles"], res["sitios_chao"]))
sys.exit(0 if ok else 1)
