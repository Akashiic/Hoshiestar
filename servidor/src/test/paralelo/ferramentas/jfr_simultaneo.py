#!/usr/bin/env python3
"""Le 'jfr print --events jdk.ExecutionSample <arq>' da entrada e conta, por instante de amostragem (bloco de 8 ms), quantas
threads 'Hoshiestar Regiao #i' estavam ao mesmo tempo dentro de codigo do paralelo (hoshiestar.paralelo.Lote.ticar: a espera
de teste de 20 ms e o tick do tile). Mostra o maximo e quantos instantes tiveram 2 ou mais. Indicacao (amostragem), nao contagem
exata. Uso: jfr print --events jdk.ExecutionSample arq.jfr | jfr_simultaneo.py"""
import re
import sys
from collections import defaultdict

blocos = defaultdict(set)
tempos = []
cur = None
thr = None
quadros = []


def fecha():
    if cur is None or thr is None:
        return
    if "Hoshiestar Regiao" in thr and any("hoshiestar.paralelo" in q for q in quadros):
        blocos[cur // 8].add(thr)


def seg(s):
    m = re.search(r"(\d+):(\d+):(\d+)\.(\d+)", s)
    if not m:
        return None
    h, mi, se, ms = m.groups()
    return ((int(h) * 60 + int(mi)) * 60 + int(se)) * 1000 + int(ms[:3].ljust(3, "0"))


todos_ms = []
for line in sys.stdin:
    if line.startswith("jdk.ExecutionSample"):
        fecha()
        cur, thr, quadros = None, None, []
    elif "startTime" in line and cur is None:
        cur = seg(line)
        if cur is not None:
            todos_ms.append(cur)
    elif "sampledThread" in line:
        thr = line
    elif "line:" in line:
        quadros.append(line.strip())
fecha()
hist = defaultdict(int)
for b, ts in blocos.items():
    hist[len(ts)] += 1
if not blocos:
    print("nenhuma amostra de thread de regiao em codigo do paralelo")
    sys.exit(1)
print("instantes de amostragem (8 ms) com thread de regiao no paralelo: %d" % len(blocos))
for k in sorted(hist):
    print("  %d thread(s) de regiao ao mesmo tempo: %d instante(s)" % (k, hist[k]))
print("MAXIMO de threads de regiao ao mesmo tempo (amostrado): %d; instantes com 2 ou mais: %d de %d" % (
    max(hist), sum(v for k, v in hist.items() if k >= 2), len(blocos)))
