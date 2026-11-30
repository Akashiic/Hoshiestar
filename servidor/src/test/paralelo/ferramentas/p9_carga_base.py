#!/usr/bin/env python3
"""Hoshiestar - passo 9, teste 6: monta a base de carga (layout c) com o servidor LIGADO e o bot CargaA ja no jogo
(depois de scripts/aplicar-carga-sintetica.sh <copia> c --mundo-novo, que as vezes deixa o bot no spawn e manda os comandos
para chunks descarregados: 'chunks do canto NAO CARREGARAM'). Repete o tp do bot ate o chunk do canto carregar e so entao
envia os comandos da base. Uso: p9_carga_base.py <copia>"""
import os, re, subprocess, sys, time
sys.path.insert(0, "/home/user/Hoshiestar/tools")
import carga_sintetica as cs

copia = os.path.abspath(sys.argv[1])
con = cs.Console(copia)
ids, origem = cs.ler_ids_pipes(copia, con)
plano = cs.gerar_plano("c", 4, 2, ids)
import json
json.dump(plano, open(copia + "/carga-plano.json", "w"))
b = plano["bases"][0]
n = b["nome"]
print("base", n, "centro", b["centro"], "bloco_min", b["bloco_min"], "bloco_max", b["bloco_max"], flush=True)
ok = False
for tent in range(10):
    con.enviar("gamemode 1 " + n)
    con.enviar("tp %s %d %d %d" % (n, b["bloco_min"][0] - 4, cs.Y0 + 1, b["centro"][1]))
    time.sleep(20)
    x2, z2 = b["bloco_max"]
    l = con.pergunta("setblock %d 0 %d minecraft:bedrock 0" % (x2, z2), r"couldn't be placed|Block placed|outside of the world", 6)
    ok = bool(l and "outside of the world" not in l)
    print("tentativa %d: chunk do canto %s" % (tent + 1, "carregado" if ok else "ainda nao"), flush=True)
    if ok:
        break
if not ok:
    sys.exit("ERRO: chunk do canto nao carregou")
cmds = b["comandos"]
for i in range(0, len(cmds), 40):
    con.enviar(*cmds[i:i + 40])
    time.sleep(1.0)
print("%d comandos enviados" % len(cmds), flush=True)
time.sleep(30)
print("dim 0 (chunks, tile entities, entidades) =", con.chunks(), flush=True)
