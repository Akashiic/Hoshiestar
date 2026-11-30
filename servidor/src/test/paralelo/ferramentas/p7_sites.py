#!/usr/bin/env python3
"""Hoshiestar - passo 7 do Degrau B: a montagem de varias regioes elegiveis ao mesmo tempo.

Secao = 16x16 chunks = 256 blocos. Regiao = secoes com chunk carregado a ate 3 secoes uma da outra (juntam); a 4 ou mais
secoes (>= 1024 blocos entre os centros, na mesma linha de secoes) ficam separadas. Cada SITIO tem um bot parado que
mantem os chunks carregados, e algumas mini-bases (b_monta_paralelo.mini_base: bau, bau duplo, bau-armadilha, bau de
ender, mesa de encantamento, sem funil, sem comparador, sem mob).

  A, B, C, D   4 sitios isolados (secoes (0,12) (-6,0) (0,6) (0,-6); o spawn do mundo esta em (1411,167), secao (5,0), e junta com tudo a 3 secoes dele): 4 regioes, 6 mini-bases cada
  E1, E2       chunks 196 e 255 no eixo X (59 chunks entre os pontos), com raio de visao 4 (view-distance=4): os chunks
               carregados ficam nas secoes 12 e 15..16: 3 secoes de diferenca = JUNTAM (1 regiao)
  F1, F2       chunks 202 e 261 (59 chunks), raio carregado 5 (11x11 chunks por bot): secoes 12 e 16: 4 secoes de diferenca = SEPARADOS (2 regioes)
  Total: 7 regioes, 32 mini-bases, 8 bots. Bot de cada sitio: bot_pos() (centro + BOT_DZ em z).

Este modulo so descreve; quem monta e o p7_prep.py.
"""
import os
import sys

AQUI = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, AQUI)
import b_monta_paralelo as monta  # noqa: E402

DX, DZ = 16, 12   # espaco entre mini-bases dentro de um sitio (blocos)

# nome (<= 16 letras), x e z do centro, colunas, linhas
SITIOS = [
    ("SitioA", 128, 3200, 3, 2),
    ("SitioB", -1408, 128, 3, 2),
    ("SitioC", 128, 1664, 3, 2),
    ("SitioD", 128, -1408, 3, 2),
    ("ParE1", 3144, 3200, 2, 1),
    ("ParE2", 4088, 3200, 2, 1),
    ("ParF1", 3240, -3300, 2, 1),
    ("ParF2", 4184, -3300, 2, 1),
]


# Posicao do bot de cada sitio: UM lugar so define (preparo `gerar`/`construir`/`ajustar`, boots do p7_boot.py, varredura
# e simulacao usam estas funcoes). 30 blocos ao sul (+z) do centro, como nos boots do passo 7.
BOT_DZ = 30

# Regiao (letra) que cada sitio forma no jogo: E1 e E2 juntam (3 secoes), F1 e F2 ficam separados (4 secoes).
REGIAO_DO_SITIO = {"SitioA": "A", "SitioB": "B", "SitioC": "C", "SitioD": "D",
                   "ParE1": "E", "ParE2": "E", "ParF1": "F1", "ParF2": "F2"}
REGIOES = ("A", "B", "C", "D", "E", "F1", "F2")


def bot_pos(sitio):
    """(nome, x, z) onde o bot do sitio fica parado."""
    return (sitio[0], sitio[1], sitio[2] + BOT_DZ)


def bot_posicoes():
    return [bot_pos(s) for s in SITIOS]


def cantos(sitio):
    """Cantos (ox, oz) das mini-bases do sitio."""
    _, cx, cz, cols, lin = sitio
    out = []
    for r in range(lin):
        for c in range(cols):
            out.append((int(cx - cols * DX / 2) + c * DX, int(cz - lin * DZ / 2) + r * DZ))
    return out


def todas():
    """[(indice global, nome do sitio, ox, oz)]"""
    out = []
    i = 0
    for s in SITIOS:
        for (ox, oz) in cantos(s):
            out.append((i, s[0], ox, oz))
            i += 1
    return out


def montagem():
    m = monta.Montagem()
    for (i, nome, ox, oz) in todas():
        monta.mini_base(m, i, ox, oz)
    return m


def posicoes(m=None):
    m = m or montagem()
    out = set()
    for c in m.cmds:
        p = c.split()
        out.add((int(p[1]), int(p[2]), int(p[3])))
    return out


def chunks_do_sitio(sitio, raio=4):
    _, cx, cz, _, _ = sitio
    return set(((cx >> 4) + dx, (cz >> 4) + dz) for dx in range(-raio, raio + 1) for dz in range(-raio, raio + 1))


def janela_bot(sitio, raio):
    """Chunks (cx, cz) a `raio` chunks do chunk do BOT do sitio (nao do centro do sitio)."""
    _, bx, bz = bot_pos(sitio)
    return set(((bx >> 4) + dx, (bz >> 4) + dz) for dx in range(-raio, raio + 1) for dz in range(-raio, raio + 1))


def secao(x, z):
    return (x >> 8, z >> 8)


if __name__ == "__main__":
    m = montagem()
    print("%d mini-bases, %d comandos, %d sitios" % (len(todas()), len(m.cmds), len(SITIOS)))
    for s in SITIOS:
        print(s[0], "secao", secao(s[1], s[2]), "centro", s[1], s[2], "cantos", cantos(s))
