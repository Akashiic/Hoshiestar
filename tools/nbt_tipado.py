#!/usr/bin/env python3
"""Hoshiestar - NBT que GUARDA O TIPO de cada tag (para ler, mexer e gravar sem corromper).

Por que existe: tools/mundo_nbt.ler_nbt devolve int para byte, short, int e long, e list para lista e para int-array. Serve
para contar, mas se alguem regravasse o que ele leu, o chunk ficaria corrompido. Aqui cada valor e uma Tag(tipo, valor):
  tipo 1 byte, 2 short, 3 int, 4 long, 5 float, 6 double, 7 byte-array (bytes), 8 string, 9 lista, 10 compound (dict
  nome->Tag, em ordem de insercao), 11 int-array (lista de int).
  Lista: Tag(9, (tipo_dos_elementos, [valores crus: int/float/bytes/str/dict/list, sem Tag])).
So biblioteca padrao. Nao toca em arquivo nenhum.
"""
import struct
from collections import namedtuple

Tag = namedtuple("Tag", "tipo valor")

_FMT = {1: ">b", 2: ">h", 3: ">i", 4: ">q", 5: ">f", 6: ">d"}


def B(v): return Tag(1, v)
def S(v): return Tag(2, v)
def I(v): return Tag(3, v)
def L(v): return Tag(4, v)
def F(v): return Tag(5, v)
def D(v): return Tag(6, v)
def BA(v): return Tag(7, bytes(v))
def STR(v): return Tag(8, v)
def IA(v): return Tag(11, list(v))
def CMP(d=None): return Tag(10, dict(d or {}))


def LST(tipo, itens):
    """Lista de tags do mesmo tipo. Para lista de compound, `itens` e uma lista de dict nome->Tag."""
    return Tag(9, (tipo, list(itens)))


class Fim(Exception):
    pass


def _ler(b, p, fmt):
    n = struct.calcsize(fmt)
    if p + n > len(b):
        raise Fim()
    return struct.unpack_from(fmt, b, p)[0], p + n


def _cru(b, p, t):
    """Le o valor cru (sem Tag) de tipo t em p. Devolve (valor, nova posicao)."""
    if t in _FMT:
        return _ler(b, p, _FMT[t])
    if t == 7:
        n, p = _ler(b, p, ">i")
        if n < 0 or p + n > len(b):
            raise Fim()
        return bytes(b[p:p + n]), p + n
    if t == 8:
        n, p = _ler(b, p, ">H")
        if p + n > len(b):
            raise Fim()
        return b[p:p + n].decode("utf-8", "surrogateescape"), p + n
    if t == 9:
        et, p = _ler(b, p, ">b")
        n, p = _ler(b, p, ">i")
        if n < 0 or (n and et == 0):
            raise ValueError("lista invalida")
        out = []
        for _ in range(n):
            v, p = _cru(b, p, et)
            out.append(v)
        return (et, out), p
    if t == 10:
        d = {}
        while True:
            et, p = _ler(b, p, ">b")
            if et == 0:
                return d, p
            n, p = _ler(b, p, ">H")
            if p + n > len(b):
                raise Fim()
            nome = b[p:p + n].decode("utf-8", "surrogateescape")
            p += n
            v, p = _cru(b, p, et)
            d[nome] = Tag(et, v)
    if t == 11:
        n, p = _ler(b, p, ">i")
        if n < 0 or p + 4 * n > len(b):
            raise Fim()
        return list(struct.unpack_from(">%di" % n, b, p)), p + 4 * n
    raise ValueError("tipo de NBT desconhecido: %d" % t)


def ler(dados):
    """NBT descomprimido -> (nome_da_raiz, Tag compound)."""
    t, p = _ler(dados, 0, ">b")
    if t != 10:
        raise ValueError("a raiz do NBT nao e compound")
    n, p = _ler(dados, p, ">H")
    nome = dados[p:p + n].decode("utf-8", "surrogateescape")
    v, _ = _cru(dados, p + n, 10)
    return nome, Tag(10, v)


def _txt(s):
    return s.encode("utf-8", "surrogateescape")


def _esc(t, v, out):
    if t in _FMT:
        out.append(struct.pack(_FMT[t], v))
    elif t == 7:
        out.append(struct.pack(">i", len(v)))
        out.append(bytes(v))
    elif t == 8:
        b = _txt(v)
        out.append(struct.pack(">H", len(b)))
        out.append(b)
    elif t == 9:
        et, itens = v
        out.append(struct.pack(">bi", et, len(itens)))
        for x in itens:
            _esc(et, x.valor if isinstance(x, Tag) else x, out)
    elif t == 10:
        for nome, tag in v.items():
            out.append(struct.pack(">b", tag.tipo))
            b = _txt(nome)
            out.append(struct.pack(">H", len(b)))
            out.append(b)
            _esc(tag.tipo, tag.valor, out)
        out.append(b"\x00")
    elif t == 11:
        out.append(struct.pack(">i", len(v)))
        out.append(struct.pack(">%di" % len(v), *v))
    else:
        raise ValueError("tipo de NBT desconhecido: %d" % t)


def escrever(tag, nome=""):
    """Tag compound -> bytes de NBT (descomprimido), com a raiz chamada `nome`."""
    out = [struct.pack(">b", tag.tipo)]
    b = _txt(nome)
    out.append(struct.pack(">H", len(b)))
    out.append(b)
    _esc(tag.tipo, tag.valor, out)
    return b"".join(out)


def pegar(tag, *caminho):
    """Desce por nomes de compound. Devolve a Tag ou None."""
    for c in caminho:
        if tag is None or tag.tipo != 10:
            return None
        tag = tag.valor.get(c)
    return tag
