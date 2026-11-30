#!/usr/bin/env python3
"""Hoshiestar - passo 7 (7b): diz QUAIS regioes formaram lote em um boot. E INFERENCIA, nao leitura direta: o jogo nao
lista as regioes de cada lote (o `hoshie paralelo estado` so da totais; `motivos` soma por texto e guarda um exemplo so).

Como infere (tudo offline, so le o console e o mundo; nunca imprime config):
  1. Do console do boot (ultima resposta de cada comando): `estado` -> regioes elegiveis X, tiles no contexto da fase T;
     `hoshie regioes` -> chunks e tiles por regiao (caixa x/z); `motivos` -> classes G3 e exemplo.
  2. Da SIMULACAO (p7_janela.py) sobre o mundo salvo que o boot usou e o raio R da janela (R = (sqrt(chunks de uma
     regiao de 1 bot) - 1) / 2, lido do `hoshie regioes`, ou --raio): que regioes ficam elegiveis e quantos tiles dao.
  3. Conferencia: |elegiveis simuladas| == X e soma dos tiles simulados == T, e (se ha `hoshie regioes`) tiles por regiao
     do jogo == simulados (o jogo pode ter ATE 'invalidos ignorados' a mais por regiao: o `hoshie regioes` conta tambem os
     tiles removidos ha pouco). So com as tres batendo diz 'CONFERE'; senao diz 'NAO CONFERE' e NAO escolhe.
  4. Para mostrar que a soma sozinha e ambigua (A=B=C=36, E=F1=F2=24): lista todos os conjuntos de regioes (com tile) de
     tamanho X cuja soma de tiles do jogo e T.

Uso: p7_lotes.py <console.log> --mundo <pasta do mundo do boot> [--raio R] [--ticam id,id,...|todos] [--extra x,z,regiao]
     (--mundo e a base que o boot restaurou: para `religar` a --base dele; para os congelados, a base do cenario)
rc 0 = CONFERE; rc 1 = nao confere; rc 2 = faltam dados no console.
"""
import itertools
import math
import os
import re
import sys

AQUI = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, AQUI)
import p7_janela as J  # noqa: E402
import p7_sites as sites  # noqa: E402

RE_ESTADO = re.compile(r"regioes elegiveis (\d+) de (\d+) com tile; tiles no contexto da fase (\d+) de (\d+) validos(?: \(sem regiao: (\d+); invalidos ignorados: (\d+))?")
RE_REGIAO = re.compile(r"#(\d+) dim 0 x (-?\d+)\.\.(-?\d+) z (-?\d+)\.\.(-?\d+) \| (\d+) chunks (\d+) tiles (\d+) ents \|.*\| ([^|]*)$")
RE_MOTIVO = re.compile(r"(\d+)x\s+((?:G\d|portao da dimensao): [^\n]*?)\s+\(ex\.: (-?\d+), (-?\d+), (-?\d+)\)")


def ler_console(caminho):
    txt = open(caminho, errors="replace").read().splitlines()
    estados, regioes, motivos = [], [], []
    bloco = None
    for l in txt:
        m = RE_ESTADO.search(l)
        if m:
            estados.append(tuple(int(x) for x in m.groups()[:4]) + (int(m.group(6) or 0),))
        m = RE_REGIAO.search(l.rstrip())
        if m:
            if bloco is None:
                bloco = []
                regioes.append(bloco)
            g = m.groups()
            bloco.append(dict(id=int(g[0]), x0=int(g[1]), x1=int(g[2]), z0=int(g[3]), z1=int(g[4]), chunks=int(g[5]),
                              tiles=int(g[6]), estado=g[8].strip()))
        elif bloco is not None and "dim 0" not in l:
            bloco = None
        m = RE_MOTIVO.search(l)
        if m:
            motivos.append((int(m.group(1)), m.group(2).strip(), tuple(int(m.group(k)) for k in (3, 4, 5))))
    return estados, regioes, motivos


def regiao_da_caixa(caixas, x, z):
    for c in caixas:
        if c["x0"] <= x <= c["x1"] and c["z0"] <= z <= c["z1"]:
            return c
    return None


def letra_da_caixa(caixa, bots):
    """Letras de regiao (A..F2) cujos bots caem na caixa do jogo."""
    return sorted({reg for _, reg, x, z in bots if caixa["x0"] <= x <= caixa["x1"] and caixa["z0"] <= z <= caixa["z1"]},
                  key=lambda k: sites.REGIOES.index(k))


def raio_dos_chunks(caixas, bots):
    """R tal que (2R+1)^2 = chunks de alguma regiao de 1 bot so (a menor); None se nao for quadrado perfeito."""
    sozinhas = [c["chunks"] for c in caixas if len(letra_da_caixa(c, bots)) == 1 and c["estado"] != "protegida (spawn)"]
    if not sozinhas:
        return None
    n = min(sozinhas)
    lado = int(round(math.sqrt(n)))
    return (lado - 1) // 2 if lado * lado == n and lado % 2 == 1 else None


def analisar(console, mundo, raio=None, ticam=J.TICAM_P7, extras=(), saida=print):
    estados, blocos, motivos = ler_console(console)
    bots = J.bots_padrao()
    out = {"ok": False, "rc": 2}
    saida("### %s" % os.path.basename(console))
    saida("INFERENCIA: o jogo nao lista as regioes de cada lote; abaixo, simulacao do mundo salvo conferida contra os totais do console.")
    if not estados:
        saida("faltam dados: o console nao tem nenhuma resposta de 'hoshie paralelo estado' (regioes elegiveis ...)")
        return out
    distintos = []
    for e in estados:
        if e not in distintos:
            distintos.append(e)
    saida("estado no console (elegiveis, com_tile, tiles_fase, tiles_validos, invalidos_ignorados), %d leituras, %d valores distintos: %s" % (
        len(estados), len(distintos), distintos[:6]))
    el_obs, com_tile, tiles_obs, validos, invalidos = estados[-1]
    invalidos_max = max(e[4] for e in estados)
    saida("ultima leitura: %d regioes elegiveis de %d com tile; %d tiles no contexto da fase (de %d validos; %d invalidos ignorados)" % (
        el_obs, com_tile, tiles_obs, validos, invalidos))
    caixas = blocos[-1] if blocos else []
    por_letra_jogo = {}
    if caixas:
        R = raio if raio is not None else raio_dos_chunks(caixas, bots)
        saida("hoshie regioes no console: %d regioes; caixas ligadas aos sitios:" % len(caixas))
        for c in caixas:
            ls = letra_da_caixa(c, bots)
            saida("   #%d x %d..%d z %d..%d  %d chunks %d tiles  %s  -> sitios/regiao(oes): %s" % (
                c["id"], c["x0"], c["x1"], c["z0"], c["z1"], c["chunks"], c["tiles"], c["estado"], ",".join(ls) or "(spawn ou outra)"))
            if len(ls) == 1:
                por_letra_jogo[ls[0]] = c
            elif len(ls) > 1:
                for l in ls:
                    por_letra_jogo[l] = c
    else:
        R = raio
        saida("o console nao tem 'hoshie regioes': sem caixas por regiao (conferencia por regiao fica de fora)")
    if R is None:
        saida("faltam dados: nao deu para deduzir o raio R da janela; passe --raio")
        return out
    saida("raio R da janela por bot: %d (%dx%d chunks) %s" % (R, 2 * R + 1, 2 * R + 1, "(--raio)" if raio is not None else "(dos chunks do hoshie regioes)"))
    if motivos:
        vistos = {}
        for n, t, pos in motivos:
            vistos[t] = pos
        saida("motivos (ultimo exemplo de cada texto): %s" % "; ".join("%s ex. %s" % (t, pos) for t, pos in list(vistos.items())[:8]))
    res = J.simular(mundo, R, bots, ticam, extras=extras)
    saida("simulacao (mundo %s):" % os.path.basename(mundo.rstrip("/")))
    J.imprimir(res)
    el_sim, soma_sim = J.eleg_e_tiles(res)
    falhas = []
    if len(el_sim) != el_obs:
        falhas.append("elegiveis: simulado %d, console %d" % (len(el_sim), el_obs))
    if soma_sim != tiles_obs:
        falhas.append("tiles na fase: simulado %d, console %d" % (soma_sim, tiles_obs))
    # tiles por regiao: a caixa do jogo conta TODOS os tiles que ticam na regiao; a juntada (E) soma E1+E2 numa caixa so
    vistas = set()
    for letra, c in por_letra_jogo.items():
        if c["id"] in vistas:
            continue
        vistas.add(c["id"])
        ls = letra_da_caixa(c, bots)
        prev = sum(res[l]["tiles"] for l in ls if l in res)
        # o `hoshie regioes` conta a lista inteira de tiles, inclusive os INVALIDOS (removidos ha pouco, que o classificador
        # ignora: 'invalidos ignorados' do estado): o jogo pode ter ate esse tanto a mais que a simulacao, nunca a menos
        sobra = c["tiles"] - prev
        if not 0 <= sobra <= invalidos_max:
            falhas.append("regiao #%d (%s): tiles do jogo %d, simulado %d (tolerancia: ate %d a mais, tiles invalidos)" % (
                c["id"], "+".join(ls), c["tiles"], prev, invalidos_max))
    # a soma sozinha e ambigua: lista os conjuntos possiveis so pelos numeros do jogo
    if caixas:
        cand = [(c["id"], ",".join(letra_da_caixa(c, bots)), c["tiles"]) for c in caixas if letra_da_caixa(c, bots)]
        sols = [s for s in itertools.combinations(cand, el_obs) if sum(x[2] for x in s) == tiles_obs]
        saida("so pelos numeros do jogo: %d conjunto(s) de %d regioes somam %d tiles (ambiguo se mais de 1): %s" % (
            len(sols), el_obs, tiles_obs, ["+".join(x[1] for x in s) for s in sols][:6]))
    out["elegiveis_sim"] = el_sim
    out["tiles_sim"] = soma_sim
    if falhas:
        saida("NAO CONFERE (nao escolho conjunto): " + "; ".join(falhas))
        out["rc"] = 1
        return out
    saida("CONFERE (inferencia): regioes que formaram lote: %s; %d tiles na fase" % (" ".join(el_sim), soma_sim))
    out["ok"] = True
    out["rc"] = 0
    return out


def main(argv):
    if not argv or argv[0] in ("-h", "--help"):
        sys.exit(__doc__)
    console = argv[0]
    mundo = raio = None
    ticam = J.TICAM_P7
    extras = []
    k = 1
    while k < len(argv):
        if argv[k] == "--mundo":
            mundo = argv[k + 1]
        elif argv[k] == "--raio":
            raio = int(argv[k + 1])
        elif argv[k] == "--ticam":
            ticam = None if argv[k + 1] == "todos" else tuple(argv[k + 1].split(","))
        elif argv[k] == "--extra":
            x, z, reg = argv[k + 1].split(",")
            extras.append((int(x), int(z), reg))
        else:
            sys.exit("argumento desconhecido: " + argv[k])
        k += 2
    if not mundo:
        sys.exit("falta --mundo")
    return analisar(console, mundo, raio, ticam, extras)["rc"]


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
