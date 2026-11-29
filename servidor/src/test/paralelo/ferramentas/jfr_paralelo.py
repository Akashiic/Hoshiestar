#!/usr/bin/env python3
"""Le 'jfr print --events jdk.ExecutionSample' da entrada e conta, nas amostras da thread do servidor, quantas tem codigo
do paralelo em algum quadro, quantas no topo, e a parte da fase (FaseParalela, Barreira, OrdenadaJogo.fimDoLaco)."""
import sys
tot = srv = par = topo = fase = fasetopo = 0
onde = {}
cur = []; thr = None
def flush():
    global tot, srv, par, topo, fase, fasetopo
    if thr is None:
        return
    tot += 1
    if 'Server thread' not in thr:
        return
    srv += 1
    quadros = [l.strip() for l in cur if 'line:' in l]
    p = [q for q in quadros if 'hoshiestar.paralelo' in q]
    if p:
        par += 1
        f = [q for q in p if 'FaseParalela' in q or 'Barreira' in q or 'OrdenadaJogo.fimDoLaco' in q or 'OrdenadaJogo.corpo' in q or 'ParaleloJogo' in q]
        if f:
            fase += 1
        if quadros and 'hoshiestar.paralelo' in quadros[0]:
            topo += 1
            k = quadros[0].split('line:')[0].strip()
            onde[k] = onde.get(k, 0) + 1
            if f and ('FaseParalela' in quadros[0] or 'Barreira' in quadros[0] or 'ParaleloJogo' in quadros[0] or 'OrdenadaJogo' in quadros[0]):
                fasetopo += 1
for line in sys.stdin:
    if line.startswith('jdk.ExecutionSample'):
        flush(); cur = []; thr = None
    elif 'sampledThread' in line:
        thr = line
    else:
        cur.append(line)
flush()
print("amostras: %d; thread do servidor: %d" % (tot, srv))
if srv:
    print("  com codigo do paralelo em algum quadro: %d (%.2f%%); no topo: %d (%.2f%%)" % (par, 100.0 * par / srv, topo, 100.0 * topo / srv))
    print("  da fase (FaseParalela, Barreira, ParaleloJogo, fim do laco) em algum quadro: %d (%.2f%%); no topo: %d (%.2f%%)" % (fase, 100.0 * fase / srv, fasetopo, 100.0 * fasetopo / srv))
    for k, v in sorted(onde.items(), key=lambda kv: -kv[1])[:12]:
        print("    %5d  %s" % (v, k))
