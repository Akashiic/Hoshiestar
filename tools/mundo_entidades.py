#!/usr/bin/env python3
"""Hoshiestar - conta, OFFLINE, entidades por tipo e UUID repetido num mundo SALVO (arquivos .mca), por dimensao.

Complementa tools/mundo_contar.py (que conta item e energia). Le Level.Entities (e as montarias em 'Riding', aninhadas), as
tile entities (e qualquer entidade guardada dentro de uma tile: sub-compound com 'id' de texto e UUIDMost/UUIDLeast) e conta:
  * entidade por tipo ('id'), por dimensao;
  * entidade com CustomName ('marcada <nome> <n>') e item com nome (tag.display.Name: 'marcador <nome> <n>', somando Count, em
    qualquer lugar do NBT: bau, item no chao, equipamento);
  * UUID (UUIDMost,UUIDLeast) que aparece mais de uma vez, na dimensao e entre dimensoes, com os locais;
  * chunk que nao da para ler (setor ruim, sem Level): linha propria, nunca em silencio.
Saida ordenada e sem hora nem caminho: duas execucoes sobre o mesmo mundo dao texto igual (compare com 'diferenca').

Uso:
  mundo_entidades.py <pasta-do-mundo> [--saida arq]
  mundo_entidades.py diferenca <arq-antes> <arq-depois>     # imprime o que difere; codigo 0 se nada difere
So le. Rode com o servidor parado ou depois de 'save-all'.
"""
import argparse
import gzip
import os
import struct
import sys
import zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import mundo_nbt as N  # noqa: E402
import regiao_escrita as R  # noqa: E402


def chunks_com_estado(mundo, dim, pasta):
    """Gera (cx, cz, estado, level): estado 'ok', 'ilegivel' (setor/zlib/NBT ruim) ou 'sem_level'. level so no 'ok'."""
    import re
    for nome in sorted(os.listdir(pasta)):
        m = re.match(r"^r\.(-?\d+)\.(-?\d+)\.mca$", nome)
        if not m:
            continue
        rx, rz = int(m.group(1)), int(m.group(2))
        with open(os.path.join(pasta, nome), "rb") as f:
            d = f.read()
        if len(d) < 8192:
            continue
        for i in range(1024):
            loc = struct.unpack_from(">I", d, 4 * i)[0]
            off, cnt = loc >> 8, loc & 0xFF
            if off == 0 or cnt == 0:
                continue
            cx0, cz0 = rx * 32 + (i % 32), rz * 32 + (i // 32)
            p = off * 4096
            try:
                if p + 5 > len(d):
                    raise ValueError("fora do arquivo")
                n, comp = struct.unpack_from(">IB", d, p)
                blob = d[p + 5:p + 4 + n]
                if n < 1 or p + 4 + n > len(d) or comp not in (1, 2):
                    raise ValueError("cabecalho do setor ruim")
                raw = zlib.decompress(blob) if comp == 2 else gzip.decompress(blob)
                nbt = N.ler_nbt(raw)
            except Exception:
                yield cx0, cz0, "ilegivel", None
                continue
            if not isinstance(nbt.get("Level"), dict):
                yield cx0, cz0, "sem_level", None
                continue
            yield cx0, cz0, "ok", nbt["Level"]


def _uuid(e):
    if "UUIDMost" in e and "UUIDLeast" in e:
        return "%016x%016x" % (e["UUIDMost"] & 0xFFFFFFFFFFFFFFFF, e["UUIDLeast"] & 0xFFFFFFFFFFFFFFFF)
    return None


def _entidades_em(e, destino):
    """e e uma entidade: poe nela e na montaria ('Riding', aninhada) em destino."""
    while isinstance(e, dict):
        destino.append(e)
        e = e.get("Riding")


def _achar_entidades_de_tile(v, saida):
    """Sub-compounds que parecem entidade (id de texto + UUID) dentro de uma tile."""
    if isinstance(v, dict):
        if isinstance(v.get("id"), str) and "UUIDMost" in v and "UUIDLeast" in v:
            _entidades_em(v, saida)
            return
        for f in v.values():
            if isinstance(f, (dict, list)):
                _achar_entidades_de_tile(f, saida)
    elif isinstance(v, list):
        for x in v:
            if isinstance(x, (dict, list)):
                _achar_entidades_de_tile(x, saida)


def _marcadores(v, acc):
    """Soma Count de item cujo tag.display.Name existe, em qualquer lugar."""
    if isinstance(v, dict):
        t = v.get("tag")
        if isinstance(t, dict) and isinstance(t.get("display"), dict) and isinstance(t["display"].get("Name"), str) \
                and isinstance(v.get("Count"), int):
            acc[t["display"]["Name"]] = acc.get(t["display"]["Name"], 0) + v["Count"]
        for f in v.values():
            if isinstance(f, (dict, list)):
                _marcadores(f, acc)
    elif isinstance(v, list):
        for x in v:
            if isinstance(x, (dict, list)):
                _marcadores(x, acc)


def contar(mundo):
    """Devolve dict: por dimensao {'chunks','ilegiveis','sem_level','tipos','tile_tipos','marcadas','marcadores','sem_uuid'} e
    'uuids' global {uuid: [(dim,cx,cz,local,tipo)]}."""
    dims = R.regioes_do_mundo(mundo)
    res = {"dims": {}, "uuids": {}}
    for dim, pasta in dims:
        d = dict(chunks=0, ilegiveis=[], sem_level=[], tipos={}, tile_tipos={}, marcadas={}, marcadores={}, sem_uuid=0)
        res["dims"][dim] = d
        for cx, cz, estado, lv in chunks_com_estado(mundo, dim, pasta):
            if estado != "ok":
                d["ilegiveis" if estado == "ilegivel" else "sem_level"].append((cx, cz))
                continue
            d["chunks"] += 1
            for tipo_local, lista in (("chunk", lv.get("Entities", [])), ("tile", lv.get("TileEntities", []))):
                for raiz in lista:
                    if not isinstance(raiz, dict):
                        continue
                    ents = []
                    if tipo_local == "chunk":
                        _entidades_em(raiz, ents)
                    else:
                        _achar_entidades_de_tile(raiz, ents)
                    for e in ents:
                        tid = str(e.get("id", "?"))
                        alvo = d["tipos"] if tipo_local == "chunk" else d["tile_tipos"]
                        chave = tid if tipo_local == "chunk" else "%s/%s" % (raiz.get("id", "?"), tid)
                        alvo[chave] = alvo.get(chave, 0) + 1
                        u = _uuid(e)
                        if u is None:
                            d["sem_uuid"] += 1
                        else:
                            res["uuids"].setdefault(u, []).append((dim, cx, cz, tipo_local, tid))
                        nome = e.get("CustomName")
                        if isinstance(nome, str) and nome:
                            d["marcadas"][nome] = d["marcadas"].get(nome, 0) + 1
                    _marcadores(raiz, d["marcadores"])
    return res


def escrever(f, res):
    for dim in sorted(res["dims"]):
        d = res["dims"][dim]
        f.write("dim %d chunks %d ilegiveis %d sem_level %d entidades %d entidades_em_tile %d sem_uuid %d\n" % (
            dim, d["chunks"], len(d["ilegiveis"]), len(d["sem_level"]), sum(d["tipos"].values()), sum(d["tile_tipos"].values()),
            d["sem_uuid"]))
        for c in sorted(d["ilegiveis"]):
            f.write("ilegivel %d %d %d\n" % (dim, c[0], c[1]))
        for c in sorted(d["sem_level"]):
            f.write("sem_level %d %d %d\n" % (dim, c[0], c[1]))
        for k in sorted(d["tipos"]):
            f.write("entidade %d %s %d\n" % (dim, k, d["tipos"][k]))
        for k in sorted(d["tile_tipos"]):
            f.write("entidade-em-tile %d %s %d\n" % (dim, k, d["tile_tipos"][k]))
        for k in sorted(d["marcadas"]):
            f.write("marcada %d %s %d\n" % (dim, k, d["marcadas"][k]))
        for k in sorted(d["marcadores"]):
            f.write("marcador %d %s %d\n" % (dim, k, d["marcadores"][k]))
    rep = {u: v for u, v in res["uuids"].items() if len(v) > 1}
    f.write("uuids %d repetidos %d\n" % (len(res["uuids"]), len(rep)))
    for u in sorted(rep):
        locais = sorted(rep[u])
        f.write("uuid-repetido %s x%d %s\n" % (u, len(locais), " ".join("%d:%d,%d:%s:%s" % l for l in locais)))


def texto(res):
    import io
    b = io.StringIO()
    escrever(b, res)
    return b.getvalue()


def ler_saida(texto_):
    """Linhas de dado (sem o cabecalho 'dim' e sem 'uuids'): {(tipo, resto sem numero final): numero} para comparar."""
    out = {}
    for l in texto_.splitlines():
        p = l.split()
        if not p or p[0] in ("dim", "uuids"):
            continue
        if p[0] == "uuid-repetido":
            out[("uuid-repetido", p[1])] = p[2]
        elif p[0] in ("ilegivel", "sem_level"):
            out[(p[0], " ".join(p[1:]))] = "1"
        else:
            out[(p[0], " ".join(p[1:-1]))] = p[-1]
    return out


def diferenca(a, b):
    ia, ib = ler_saida(open(a).read()), ler_saida(open(b).read())
    dif = 0
    for k in sorted(set(ia) | set(ib)):
        if ia.get(k) != ib.get(k):
            dif += 1
            print("%s %s antes %s depois %s" % (k[0], k[1], ia.get(k, "-"), ib.get(k, "-")))
    print("linhas com diferenca: %d" % dif)
    return dif


def main():
    if len(sys.argv) > 1 and sys.argv[1] == "diferenca":
        sys.exit(1 if diferenca(sys.argv[2], sys.argv[3]) else 0)
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("mundo")
    ap.add_argument("--saida")
    a = ap.parse_args()
    f = open(a.saida, "w") if a.saida else sys.stdout
    escrever(f, contar(a.mundo))
    if a.saida:
        f.close()


if __name__ == "__main__":
    main()
