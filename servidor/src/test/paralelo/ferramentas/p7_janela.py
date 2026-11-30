#!/usr/bin/env python3
"""Hoshiestar - passo 7 (complemento 7b): simula, OFFLINE, quais regioes ficam elegiveis para a fase paralela.

So le o mundo salvo (nao liga servidor, nao imprime config). Entradas: a pasta do mundo, a posicao de cada bot (por
padrao p7_sites.bot_posicoes(), o MESMO lugar do preparo e dos boots), a regiao (letra) de cada bot, o raio R da janela
carregada por bot ((2R+1)x(2R+1) chunks; R = distancia de visao) e a lista das classes de tile que ticam e derrubam a
regiao (G3). E uma SIMULACAO das regras do classificador (causa-passo7 E1; veio de causa-p7/janela.py), nao o jogo:
  - G1: tile da onda 1 com algum chunk do 3x3 em volta fora da janela da regiao  -> a regiao cai
  - G3: tile fora da onda 1 e de classe que tica (lista `ticam`; None = todo tile fora da onda 1)  -> a regiao cai
  - elegivel = nenhum G1, nenhum G3 e pelo menos um tile da onda 1
Os tiles da camada funda do AkashicBellow (y < 0) vem de 'AkashicBellowDeepTiles' (no jogo ficam no mapa normal do chunk).
Quem usa isto para dizer 'quais regioes formaram lote' esta fazendo INFERENCIA (p7_lotes.py).

Uso: p7_janela.py <mundo> <R> [classes_que_ticam,...] [--extra x,z,regiao ...] [--bots-dz N]
  --extra  acrescenta uma janela (ex.: onde um bot foi teleportado ate um bau); pode repetir
"""
import os
import sys
from collections import Counter, defaultdict

AQUI = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, AQUI)
TOOLS = os.environ.get("HOSHIE_TOOLS", "/home/user/Hoshiestar/tools")
sys.path.insert(0, TOOLS)
import p7_sites as sites  # noqa: E402

ONDA1 = ("Chest", "EnderChest", "EnchantTable")      # ids de TileEntity de mesa, bau (e armadilha) e bau de ender
# Classes (ids de NBT) que ticavam e derrubaram regioes nos boots do passo 7 e do 7b (linhas G3 do `motivos` do console:
# TileEntityMobSpawner, TileEntityRift, TileEntityArcaneWorkbench, TileExtendedNode e TileEntityCrystalPylon, esta ultima
# vista no boot `ajustar` do 7b; o id de NBT dela e 'CCchroma.pylon'). Classe nova nos motivos = acrescentar aqui, senao a
# simulacao acha elegivel uma regiao que o jogo derruba (`p7_lotes.py` acusa: NAO CONFERE).
TICAM_P7 = ("MobSpawner", "TileEntityRift", "wizardryArcaneWorkbenchTileEntity", "TileExtendedNode", "CCchroma.pylon")


def janelas(bots, R):
    """bots: [(nome, regiao, x, z)] -> {regiao: set((cx, cz))}"""
    out = defaultdict(set)
    for _, reg, x, z in bots:
        bx, bz = x >> 4, z >> 4
        for dx in range(-R, R + 1):
            for dz in range(-R, R + 1):
                out[reg].add((bx + dx, bz + dz))
    return out


def bots_padrao(dz=None):
    """[(nome, regiao, x, z)] com a posicao de p7_sites.bot_pos (ou com outro deslocamento em z, so para comparar)."""
    out = []
    for s in sites.SITIOS:
        nome, x, z = sites.bot_pos(s)
        if dz is not None:
            z = s[2] + dz
        out.append((nome, sites.REGIAO_DO_SITIO[nome], x, z))
    return out


def simular(mundo, R, bots=None, ticam=TICAM_P7, onda1=ONDA1, extras=()):
    """Devolve {regiao: dict(onda1=[(id,x,y,z,fundo)], g1=[...], bloqueadores={classe: n}, nao_ticam={classe: n},
    elegivel=bool, tiles=int)}. `extras`: [(x, z, regiao)] janelas a mais (bot teleportado)."""
    import mundo_nbt as N
    bots = list(bots) if bots is not None else bots_padrao()
    carregado = janelas(bots, R)
    for x, z, reg in extras:
        carregado[reg] |= janelas([("extra", reg, x, z)], R)[reg]
    todos = set().union(*carregado.values())
    dono = defaultdict(list)
    for g, cs in carregado.items():
        for c in cs:
            dono[c].append(g)
    tiles = defaultdict(list)
    for cx, cz, lv in N.todos_os_chunks(mundo, 0, lambda a, b: (a, b) in todos):
        for chave in ("TileEntities", "AkashicBellowDeepTiles"):
            for t in lv.get(chave, []) or []:
                i = str(t.get("id"))
                if "lichen" in i:
                    continue
                for g in dono[(cx, cz)]:
                    tiles[g].append((i, t.get("x"), t.get("y"), t.get("z"), chave == "AkashicBellowDeepTiles"))
    res = {}
    for g in sorted(carregado, key=lambda k: sites.REGIOES.index(k) if k in sites.REGIOES else 99):
        o1 = [t for t in tiles[g] if t[0] in onda1]
        outros = Counter(t[0] for t in tiles[g] if t[0] not in onda1)
        g1 = [t for t in o1 if any(((t[1] >> 4) + dx, (t[3] >> 4) + dz) not in carregado[g]
                                   for dx in (-1, 0, 1) for dz in (-1, 0, 1))]
        bloq = {k: v for k, v in outros.items() if ticam is None or k in ticam}
        nao = {k: v for k, v in outros.items() if k not in bloq}
        res[g] = dict(onda1=o1, g1=g1, bloqueadores=bloq, nao_ticam=nao,
                      elegivel=bool(o1) and not bloq and not g1,
                      tiles=len(o1) + (sum(v for k, v in outros.items() if ticam is not None and k in ticam)))
    return res


def eleg_e_tiles(res):
    el = [g for g, d in res.items() if d["elegivel"]]
    return el, sum(len(res[g]["onda1"]) for g in el)


def imprimir(res):
    for g, d in res.items():
        fundo = sum(1 for t in d["onda1"] if t[4])
        print("%-2s onda1=%2d (fundo y<0: %d) G1=%d bloqueadores=%s outros_nao_ticam=%s -> %s; tiles que ticam (previsto) %d" % (
            g, len(d["onda1"]), fundo, len(d["g1"]), d["bloqueadores"], d["nao_ticam"],
            "ELEGIVEL" if d["elegivel"] else "inelegivel", d["tiles"]))
    el, soma = eleg_e_tiles(res)
    print("elegiveis:", el, "tiles na fase:", soma)


def main(argv):
    extras = []
    dz = None
    args = []
    k = 0
    while k < len(argv):
        if argv[k] == "--extra":
            x, z, reg = argv[k + 1].split(",")
            extras.append((int(x), int(z), reg))
            k += 2
        elif argv[k] == "--bots-dz":
            dz = int(argv[k + 1])
            k += 2
        else:
            args.append(argv[k])
            k += 1
    if len(args) < 2:
        sys.exit(__doc__)
    mundo, R = args[0], int(args[1])
    ticam = tuple(args[2].split(",")) if len(args) > 2 else TICAM_P7
    if len(args) > 2 and args[2] == "todos":
        ticam = None
    print("### %s R=%d (bots: %s; ticam: %s)" % (os.path.basename(mundo.rstrip("/")), R,
          "p7_sites.bot_pos" if dz is None else "centro+%d" % dz, "todo tile fora da onda 1" if ticam is None else ",".join(ticam)))
    imprimir(simular(mundo, R, bots_padrao(dz), ticam, extras=extras))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
