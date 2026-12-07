#!/usr/bin/env python3
"""Hoshiestar - Degrau C, passo 2: MONTAGENS offline num mundo COPIADO, para os testes de conservacao dos passos 7 a 9.

Escreve, direto nos arquivos .mca de uma copia de teste PARADA, um chunk com:
  * N entidades marcadas (porco com CustomName unico '<prefixo>-ent-001' ..., PersistenceRequired para nao sumir, UUID
    derivado do nome: o mesmo nome da sempre o mesmo UUID);
  * um bau com itens marcadores (item com tag.display.Name unico '<prefixo>-item-001' ...);
  * M itens marcadores no chao (entidade 'Item', mesma marca);
  * F molduras ('ItemFrame', penduradas num bloco de pedra posto pela montagem) com um item de nome unico '<prefixo>-moldura-001'
    ...: marcada que NAO anda (o porco marcado anda; use --entidades 0 numa area mantida carregada).
RECUSA prefixo que ja existe em qualquer chunk do mundo (nome e UUID repetidos). Se o chunk ja existe, so acrescenta (o resto do chunk fica como estava); se nao, cria um chunk plano (chao de pedra em y 63).
Devolve/grava um MANIFESTO (JSON, chaves ordenadas) com o que foi posto: nomes, UUIDs, posicoes. Depois do teste, confira com
  tools/mundo_entidades.py <mundo>   (linhas 'marcada' e 'marcador': cada nome tem de aparecer 1 vez; nenhum 'uuid-repetido')

Uso:
  montar_mundo.py <pasta-do-mundo> --chunk cx,cz [--dim 0] [--prefixo marca] [--entidades 4] [--itens-bau 4] [--itens-chao 2]
                  [--molduras 0] [--y 64] [--manifesto arq.json]
So em copia de teste parada (recusa o resto: tools/regiao_escrita.exigir_copia_parada).
NAO verificado: que o servidor 1.7.10 carrega a montagem sem reclamar (nao ha servidor aqui); o formato segue o que Entity,
EntityItem e ItemStack gravam no fonte do fork (eclipse/Clean e Crucible). A moldura segue EntityHanging/EntityItemFrame do fork (Direction,
TileX/Y/Z = o bloco da parede, Item, ItemRotation, ItemDropChance; direcao 0 = a moldura fica no lado +z da parede, em z = TileZ + 1.0625);
que ela fique pendurada em jogo (onValidSurface a cada 100 ticks) NAO foi visto num servidor.
"""
import argparse
import hashlib
import json
import struct
import sys

import porta_comum  # noqa: F401
import nbt_tipado as T
import regiao_escrita as R

ID_BAU = 54
ID_PEDRA = 1
ITEM_MARCADOR = 280        # graveto: um item do jogo base, id fixo no 1.7.10


def uuid_do_nome(nome):
    h = hashlib.md5(nome.encode("utf-8")).digest()
    return struct.unpack(">qq", h)


def _lista_double(v):
    return T.LST(6, v)


def entidade_marcada(nome, x, y, z, dim=0, tipo="Pig"):
    most, least = uuid_do_nome(nome)
    return {
        "id": T.STR(tipo), "Pos": _lista_double([x, y, z]), "Motion": _lista_double([0.0, 0.0, 0.0]),
        "Rotation": T.LST(5, [0.0, 0.0]), "FallDistance": T.F(0.0), "Fire": T.S(-1), "Air": T.S(300), "OnGround": T.B(1),
        "Dimension": T.I(dim), "Invulnerable": T.B(0), "PortalCooldown": T.I(0), "UUIDMost": T.L(most), "UUIDLeast": T.L(least),
        "HealF": T.F(10.0), "Health": T.S(10), "HurtTime": T.S(0), "DeathTime": T.S(0), "AttackTime": T.S(0), "AbsorptionAmount": T.F(0.0),
        "CustomName": T.STR(nome), "CustomNameVisible": T.B(1), "PersistenceRequired": T.B(1), "Age": T.I(0), "InLove": T.I(0),
    }


def pilha_marcada(nome, quantidade=1, item_id=ITEM_MARCADOR, slot=None):
    d = {"id": T.S(item_id), "Count": T.B(quantidade), "Damage": T.S(0),
         "tag": T.CMP({"display": T.CMP({"Name": T.STR(nome)})})}
    if slot is not None:
        d = dict([("Slot", T.B(slot))] + list(d.items()))
    return d


def item_no_chao(nome, x, y, z, dim=0, quantidade=1):
    most, least = uuid_do_nome(nome + "#chao")
    return {
        "id": T.STR("Item"), "Pos": _lista_double([x, y, z]), "Motion": _lista_double([0.0, 0.0, 0.0]),
        "Rotation": T.LST(5, [0.0, 0.0]), "FallDistance": T.F(0.0), "Fire": T.S(-1), "Air": T.S(300), "OnGround": T.B(1),
        "Dimension": T.I(dim), "Invulnerable": T.B(0), "PortalCooldown": T.I(0), "UUIDMost": T.L(most), "UUIDLeast": T.L(least),
        "Health": T.S(5), "Age": T.S(0), "Item": T.CMP(pilha_marcada(nome, quantidade)),
    }


def moldura(nome, parede, dim=0):
    """Moldura na direcao 0 (lado +z) do bloco `parede` = (x, y, z), com um item de nome unico dentro. Pos como EntityHanging.setDirection."""
    px, py, pz = parede
    most, least = uuid_do_nome(nome + "#moldura")
    return {
        "id": T.STR("ItemFrame"), "Pos": _lista_double([px + 0.5, py + 0.5, pz + 1.0625]), "Motion": _lista_double([0.0, 0.0, 0.0]),
        "Rotation": T.LST(5, [0.0, 0.0]), "FallDistance": T.F(0.0), "Fire": T.S(-1), "Air": T.S(300), "OnGround": T.B(0),
        "Dimension": T.I(dim), "Invulnerable": T.B(0), "PortalCooldown": T.I(0), "UUIDMost": T.L(most), "UUIDLeast": T.L(least),
        "Direction": T.B(0), "Dir": T.B(2), "TileX": T.I(px), "TileY": T.I(py), "TileZ": T.I(pz),
        "Item": T.CMP(pilha_marcada(nome, 1)), "ItemRotation": T.B(0), "ItemDropChance": T.F(1.0),
    }


def bau(x, y, z, nomes):
    return {"id": T.STR("Chest"), "x": T.I(x), "y": T.I(y), "z": T.I(z),
            "Items": T.LST(10, [pilha_marcada(n, 1, slot=i) for i, n in enumerate(nomes)])}


def chunk_plano(cx, cz):
    blocks = bytearray(4096)
    for i in range(16 * 16):                 # y = 15 da secao 3 (y absoluto 63)
        blocks[(15 << 8) + i] = ID_PEDRA
    sec = {"Y": T.B(3), "Blocks": T.BA(bytes(blocks)), "Data": T.BA(bytes(2048)), "SkyLight": T.BA(b"\xff" * 2048),
           "BlockLight": T.BA(bytes(2048))}
    lv = {"V": T.B(1), "xPos": T.I(cx), "zPos": T.I(cz), "LastUpdate": T.L(0), "TerrainPopulated": T.B(1), "LightPopulated": T.B(1),
          "InhabitedTime": T.L(0), "Biomes": T.BA(b"\x01" * 256), "HeightMap": T.IA([64] * 256),
          "Sections": T.LST(10, [sec]), "Entities": T.LST(10, []), "TileEntities": T.LST(10, [])}
    return T.CMP({"Level": T.CMP(lv)})


def _secao(lv, ysec):
    for s in lv["Sections"].valor[1]:
        if s["Y"].valor == ysec:
            return s
    s = {"Y": T.B(ysec), "Blocks": T.BA(bytes(4096)), "Data": T.BA(bytes(2048)), "SkyLight": T.BA(b"\xff" * 2048),
         "BlockLight": T.BA(bytes(2048))}
    lv["Sections"].valor[1].append(s)
    return s


def _zera_nibble(arr, i):
    arr[i >> 1] &= 0x0F if (i & 1) else 0xF0


def por_bloco(lv, x, y, z, bid):
    """Poe o bloco `bid` (0 a 255) em (x,y,z) do chunk. Zera tambem o meta (Data) e o Add daquela posicao: em chunk que ja existia, o
    nibble antigo ficaria colado no bloco novo (pedra com o meta de outro bloco, ou id acima de 255)."""
    s = _secao(lv, y >> 4)
    i = ((y & 15) << 8) | ((z & 15) << 4) | (x & 15)
    b = bytearray(s["Blocks"].valor)
    b[i] = bid
    s["Blocks"] = T.BA(bytes(b))
    d = bytearray(s["Data"].valor) if "Data" in s and len(s["Data"].valor) == 2048 else bytearray(2048)
    _zera_nibble(d, i)
    s["Data"] = T.BA(bytes(d))
    if "Add" in s and len(s["Add"].valor) == 2048:
        a = bytearray(s["Add"].valor)
        _zera_nibble(a, i)
        s["Add"] = T.BA(bytes(a))


def _lista(lv, nome):
    t = lv.get(nome)
    if t is None or t.tipo != 9 or (t.valor[0] == 0):
        lv[nome] = T.LST(10, [])
    elif t.valor[0] != 10:
        raise ValueError("%s nao e lista de compound" % nome)
    return lv[nome].valor[1]


def montar(mundo, dim, cx, cz, prefixo="marca", entidades=4, itens_bau=4, itens_chao=2, molduras=0, y=64):
    """Escreve a montagem e devolve o manifesto (dict). `y` e a altura de tudo (entidades, bau, itens no chao, parede da moldura; padrao 64 =
    logo acima do chao do chunk plano que a ferramenta cria). Em chunk que ja existe, escolha um `y` de ar (a ferramenta NAO limpa o terreno)."""
    R.exigir_copia_parada(mundo)
    if (entidades or itens_bau or itens_chao or molduras) and not prefixo:
        raise SystemExit("ERRO: --prefixo vazio")
    achou = R.prefixo_no_mundo(mundo, prefixo)
    if achou is not None:
        raise SystemExit("ERRO: o prefixo '%s' ja existe no mundo (dim %d, regiao %d.%d, chunk %d,%d); nomes e UUIDs sairiam repetidos. Use outro --prefixo" % ((prefixo,) + achou))
    raiz = R.ler_chunk(mundo, dim, cx, cz)
    if raiz is None:
        raiz = chunk_plano(cx, cz)
    lv = raiz.valor["Level"].valor
    x0, z0 = cx * 16, cz * 16
    man = {"dim": dim, "chunk": [cx, cz], "prefixo": prefixo, "entidades": [], "itens_bau": [], "itens_chao": [], "molduras": []}
    ents = _lista(lv, "Entities")
    for n in range(1, entidades + 1):
        nome = "%s-ent-%03d" % (prefixo, n)
        ex, ey, ez = x0 + 2.5 + (n % 8), float(y), z0 + 2.5 + (n // 8 % 8)
        ents.append(entidade_marcada(nome, ex, ey, ez, dim))
        man["entidades"].append({"nome": nome, "uuid": "%016x%016x" % tuple(u & 0xFFFFFFFFFFFFFFFF for u in uuid_do_nome(nome)),
                                 "pos": [ex, ey, ez]})
    nomes_bau = ["%s-item-%03d" % (prefixo, n) for n in range(1, itens_bau + 1)]
    if nomes_bau:
        bx, by, bz = x0 + 1, y, z0 + 1
        por_bloco(lv, bx, by, bz, ID_BAU)
        _lista(lv, "TileEntities").append(bau(bx, by, bz, nomes_bau))
        man["itens_bau"] = nomes_bau
        man["bau"] = [bx, by, bz]
    for n in range(1, itens_chao + 1):
        nome = "%s-chao-%03d" % (prefixo, n)
        ents.append(item_no_chao(nome, x0 + 12.5, y + 0.5, z0 + 2.5 + n, dim))
        man["itens_chao"].append(nome)
    for n in range(1, molduras + 1):
        nome = "%s-moldura-%03d" % (prefixo, n)
        parede = (x0 + 4 + 2 * (n - 1) % 8, y, z0 + 8 + 2 * ((n - 1) // 4))      # longe do bau (x0+1) e dos itens do chao (x0+12)
        por_bloco(lv, parede[0], parede[1], parede[2], ID_PEDRA)
        ents.append(moldura(nome, parede, dim))
        man["molduras"].append({"nome": nome, "parede": list(parede)})
    R.gravar_chunk(mundo, dim, cx, cz, raiz)
    return man


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("mundo")
    ap.add_argument("--chunk", required=True, help="cx,cz")
    ap.add_argument("--dim", type=int, default=0)
    ap.add_argument("--prefixo", default="marca")
    ap.add_argument("--entidades", type=int, default=4)
    ap.add_argument("--itens-bau", type=int, default=4)
    ap.add_argument("--itens-chao", type=int, default=2)
    ap.add_argument("--molduras", type=int, default=0)
    ap.add_argument("--y", type=int, default=64, help="altura da montagem (padrao 64; em chunk que ja existe, uma altura de ar)")
    ap.add_argument("--manifesto")
    a = ap.parse_args()
    cx, cz = [int(v) for v in a.chunk.split(",")]
    man = montar(a.mundo, a.dim, cx, cz, a.prefixo, a.entidades, a.itens_bau, a.itens_chao, a.molduras, a.y)
    txt = json.dumps(man, indent=1, sort_keys=True)
    if a.manifesto:
        open(a.manifesto, "w").write(txt + "\n")
        print("montagem gravada; manifesto em %s" % a.manifesto)
    else:
        print(txt)


if __name__ == "__main__":
    sys.exit(main())
