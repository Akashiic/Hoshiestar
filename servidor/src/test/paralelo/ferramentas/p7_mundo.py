#!/usr/bin/env python3
"""Hoshiestar - passo 7: ferramentas de mundo salvo para a montagem de varias regioes (p7_sites.py). So le.

  p7_mundo.py cmp <mundo-X> <mundo-Y> [<mundo-baseline>]
        por sitio: (1) diferencas nas posicoes da montagem (bloco e NBT inteiro do tile); (2) diferencas em tudo (blocos,
        tiles, entidades, ticks agendados) nos chunks do sitio (raio 4). Com baseline, cada diferenca do item 2 sai marcada
        'tambem-no-baseline' ou 'so-X-Y'. Saida 0 = zero diferencas nas posicoes da montagem (decisao 41a).
  p7_mundo.py contar <mundo> [<mundo> ...]
        itens por sitio (tiles + itens no chao nos chunks do sitio) e total; saida 0 se todos os totais forem iguais
  p7_mundo.py tiles <mundo>
        quantos tiles (por tipo) ha nos chunks dos sitios fora da montagem
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import p7_sites as sites  # noqa: E402

TOOLS = os.environ.get("HOSHIE_TOOLS", "/home/user/Hoshiestar/tools")
sys.path.insert(0, TOOLS)
import mundo_nbt as N  # noqa: E402
import mundo_comparar as MC  # noqa: E402


def ler(mundo, chunks):
    bl, tiles, ents, ticks = {}, {}, {}, {}
    for cx, cz, lv in N.todos_os_chunks(mundo, 0, lambda a, b: (a, b) in chunks):
        bl.update(MC.blocos(lv))
        for t in lv.get("TileEntities", []) or []:
            tiles[(t.get("x"), t.get("y"), t.get("z"))] = t
        for i, e in enumerate(lv.get("Entities", []) or []):
            p = e.get("Pos", [0, 0, 0])
            ents[(e.get("id"), round(p[0], 2), round(p[1], 2), round(p[2], 2), i)] = e
        for t in lv.get("TileTicks", []) or []:
            ticks[(t.get("x"), t.get("y"), t.get("z"), t.get("i"))] = t
    return bl, tiles, ents, ticks


def cmp(x, y, z=None):
    pos = sites.posicoes()
    ruim = 0
    tot_tiles = 0
    tot_tudo = 0
    for s in sites.SITIOS:
        ch = sites.chunks_do_sitio(s)
        bx, tx, ex, kx = ler(x, ch)
        by, ty, ey, ky = ler(y, ch)
        bz = None
        if z:
            bz, tz, ez, kz = ler(z, ch)
        P = set(p for p in pos if ((p[0] >> 4), (p[2] >> 4)) in ch)
        dif = []
        for p in sorted(P):
            if bx.get(p) != by.get(p):
                dif.append(("bloco", p, bx.get(p), by.get(p)))
            ta, tb = tx.get(p), ty.get(p)
            if (ta is None) != (tb is None) or (ta is not None and N.texto(ta) != N.texto(tb)):
                dif.append(("tile", p, ta and N.texto(ta)[:200], tb and N.texto(tb)[:200]))
        ntiles = sum(1 for p in P if p in tx)
        tudo = MC.diff_dicts(bx, by, "blocos") + MC.diff_dicts(tx, ty, "tiles") + MC.diff_dicts(ex, ey, "entidades") \
            + MC.diff_dicts(kx, ky, "ticks")
        so = 0
        if z:
            tz_ = MC.diff_dicts(bx, bz, "blocos") + MC.diff_dicts(tx, tz, "tiles") + MC.diff_dicts(ex, ez, "entidades") \
                + MC.diff_dicts(kx, kz, "ticks")
            chaves = set((d[0], d[1], d[2]) for d in tz_)
            so = sum(1 for d in tudo if (d[0], d[1], d[2]) not in chaves)
        print("%-8s montagem %d posicoes (%d tiles); diferencas na montagem: %d; chunks do sitio (%d): blocos %d/%d tiles %d/%d "
              "entidades %d/%d ticks %d/%d; diferencas em tudo: %d%s" % (
                  s[0], len(P), ntiles, len(dif), len(ch), len(bx), len(by), len(tx), len(ty), len(ex), len(ey), len(kx), len(ky),
                  len(tudo), (" (so X-Y, fora do baseline: %d)" % so) if z else ""))
        for d in dif[:10]:
            print("     MONTAGEM", d)
        for d in tudo[:6]:
            print("     (tudo)", d[:3], str(d[3])[:90], str(d[4])[:90])
        ruim += len(dif)
        tot_tiles += ntiles
        tot_tudo += len(tudo)
    print("TOTAL: diferencas nas posicoes da montagem %d (tiles da montagem comparados: %d); diferencas em tudo nos chunks dos sitios: %d" % (ruim, tot_tiles, tot_tudo))
    return 0 if ruim == 0 else 1


def contar(mundos):
    """Itens nos TILES (baus) por sitio e total; itens no CHAO contados a parte (despencam sozinhos aos 6000 ticks de idade)."""
    res = []
    for m in mundos:
        por = {}
        tot = {}
        chao = {}
        for s in sites.SITIOS:
            ch = sites.chunks_do_sitio(s)
            itens = {}
            for cx, cz, lv in N.todos_os_chunks(m, 0, lambda a, b: (a, b) in ch):
                for t in lv.get("TileEntities", []) or []:
                    for it in t.get("Items", []) or []:
                        k = "%s:%s" % (it.get("id"), it.get("Damage", 0))
                        itens[k] = itens.get(k, 0) + it.get("Count", 0)
                for e in lv.get("Entities", []) or []:
                    if e.get("id") == "Item" and isinstance(e.get("Item"), dict):
                        it = e["Item"]
                        k = "%s:%s" % (it.get("id"), it.get("Damage", 0))
                        chao[k] = chao.get(k, 0) + it.get("Count", 0)
            por[s[0]] = itens
            for k, v in itens.items():
                tot[k] = tot.get(k, 0) + v
        print("%s: itens em tiles %d (%d tipos) | no chao %d | tiles: %s" % (os.path.basename(m.rstrip("/")), sum(tot.values()), len(tot), sum(chao.values()), dict(sorted(tot.items()))))
        res.append((tot, por, chao))
    iguais = all(r[0] == res[0][0] for r in res)
    por_sitio = all(r[1] == res[0][1] for r in res)
    chao_igual = all(r[2] == res[0][2] for r in res)
    print("itens em tiles iguais entre os mundos: %s (por sitio: %s); itens no chao iguais: %s" % (iguais, por_sitio, chao_igual))
    return 0 if iguais else 1


def tiles(m):
    pos = sites.posicoes()
    n = {}
    for s in sites.SITIOS:
        ch = sites.chunks_do_sitio(s)
        for cx, cz, lv in N.todos_os_chunks(m, 0, lambda a, b: (a, b) in ch):
            for t in lv.get("TileEntities", []) or []:
                p = (t.get("x"), t.get("y"), t.get("z"))
                if p not in pos:
                    n[(s[0], t.get("id"))] = n.get((s[0], t.get("id")), 0) + 1
    print("tiles fora da montagem nos chunks dos sitios: %s" % (dict(sorted(n.items())) or "nenhum"))
    return 0


if __name__ == "__main__":
    c = sys.argv[1] if len(sys.argv) > 1 else ""
    if c == "cmp":
        sys.exit(cmp(*sys.argv[2:5]))
    if c == "contar":
        sys.exit(contar(sys.argv[2:]))
    if c == "tiles":
        sys.exit(tiles(sys.argv[2]))
    sys.exit(__doc__)
