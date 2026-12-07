#!/usr/bin/env python3
"""Hoshiestar - ESCRITA offline de arquivos de regiao (.mca, Anvil 1.7.10) numa COPIA de teste.

O resto de tools/ so le. Este modulo escreve, por isso:
  * recusa qualquer pasta de mundo que nao esteja numa copia de teste (arquivo HOSHIESTAR-TEST-ENV.txt na pasta do mundo ou na
    de cima, como scripts/prepare-test-env.sh cria);
  * recusa se ha um 'server.jar nogui' vivo com aquela copia como diretorio de trabalho (mundo aberto = arquivo trocado por baixo);
  * grava o chunk no mesmo lugar se couber nos setores que ele ja tinha, ou no fim do arquivo; os outros chunks nao mudam um byte.
Usado por servidor/src/test/porta/ferramentas/ (montagem e corrupcao). Nao fala com servidor nenhum.
"""
import gzip
import os
import re
import struct
import subprocess
import time
import zlib

import nbt_tipado as T

SETOR = 4096
# A base (de onde as copias saem) tem HOSHIESTAR-TEST-ENV.txt tambem; nunca se escreve nela.
_BASES = re.compile(r"^/srv/hoshie/base[^/]*(/|$)")


def raiz_da_copia(mundo):
    """Pasta da copia (a que tem HOSHIESTAR-TEST-ENV.txt): a do mundo ou a de cima. None se nao e copia."""
    mundo = os.path.realpath(mundo)
    for d in (mundo, os.path.dirname(mundo)):
        if os.path.isfile(os.path.join(d, "HOSHIESTAR-TEST-ENV.txt")):
            return d
    return None


def servidor_vivo_em(raiz):
    try:
        r = subprocess.run(["pgrep", "-f", "server.jar nogui"], stdout=subprocess.PIPE, universal_newlines=True)
    except OSError:
        return False
    for p in r.stdout.split():
        try:
            if os.path.realpath("/proc/%s/cwd" % p) == os.path.realpath(raiz):
                return True
        except OSError:
            pass
    return False


def exigir_copia_parada(mundo):
    """Levanta SystemExit se `mundo` nao for de uma copia de teste ou se a copia esta ligada. Devolve a raiz da copia."""
    raiz = raiz_da_copia(mundo)
    if raiz is None:
        raise SystemExit("ERRO: %s nao esta numa copia de teste (falta HOSHIESTAR-TEST-ENV.txt); nao escrevo" % mundo)
    if _BASES.match(os.path.realpath(raiz)):
        raise SystemExit("ERRO: %s e uma BASE (as copias saem dela); nao escrevo. Faca uma copia com scripts/prepare-test-env.sh" % raiz)
    if servidor_vivo_em(raiz):
        raise SystemExit("ERRO: a copia %s esta com o servidor ligado; pare com 'stop' antes de escrever no mundo" % raiz)
    return raiz


def idx(cx, cz):
    return (cx & 31) + (cz & 31) * 32


def caminho_regiao(mundo, dim, cx, cz):
    pasta = os.path.join(mundo, "region" if dim == 0 else "DIM%d/region" % dim)
    return os.path.join(pasta, "r.%d.%d.mca" % (cx >> 5, cz >> 5))


def _ler_arquivo(caminho):
    try:
        with open(caminho, "rb") as f:
            d = f.read()
    except OSError:
        d = b""
    if len(d) < 2 * SETOR:
        d = d + b"\x00" * (2 * SETOR - len(d)) if d else b"\x00" * (2 * SETOR)
    return bytearray(d)


def entrada(dados, i):
    """(offset em setores, quantidade de setores, timestamp) da tabela."""
    loc = struct.unpack_from(">I", dados, 4 * i)[0]
    ts = struct.unpack_from(">I", dados, SETOR + 4 * i)[0]
    return loc >> 8, loc & 0xFF, ts


def setores_do_chunk(caminho, cx, cz):
    """Bytes crus dos setores do chunk (incluindo cabecalho de 5 bytes), ou None se o chunk nao existe. Tambem devolve a entrada."""
    dados = _ler_arquivo(caminho)
    off, cnt, ts = entrada(dados, idx(cx, cz))
    if off == 0 or cnt == 0:
        return None
    return bytes(dados[off * SETOR:(off + cnt) * SETOR]), (off, cnt, ts)


def payload_do_chunk(caminho, cx, cz):
    """(compressao, bytes comprimidos) do chunk, ou None."""
    r = setores_do_chunk(caminho, cx, cz)
    if r is None:
        return None
    s = r[0]
    n, comp = struct.unpack_from(">IB", s, 0)
    return comp, bytes(s[5:4 + n])


def ler_chunk(mundo, dim, cx, cz):
    """Tag compound do chunk (com tipos) ou None se nao existe. Levanta se o NBT esta ruim."""
    p = payload_do_chunk(caminho_regiao(mundo, dim, cx, cz), cx, cz)
    if p is None:
        return None
    comp, blob = p
    raw = zlib.decompress(blob) if comp == 2 else gzip.decompress(blob)
    return T.ler(raw)[1]


def gravar_payload(caminho, cx, cz, blob, comp=2, ts=None):
    """Grava `blob` (ja comprimido, ou lixo de proposito) como o chunk (cx,cz). In place se couber, senao no fim."""
    os.makedirs(os.path.dirname(caminho), exist_ok=True)
    dados = _ler_arquivo(caminho)
    i = idx(cx, cz)
    off, cnt, _ = entrada(dados, i)
    corpo = struct.pack(">IB", len(blob) + 1, comp) + blob
    need = (len(corpo) + SETOR - 1) // SETOR
    if need > 255:
        raise ValueError("chunk grande demais para um .mca (%d setores)" % need)
    corpo += b"\x00" * (need * SETOR - len(corpo))
    if off == 0 or cnt == 0 or need > cnt:
        if len(dados) % SETOR:
            dados += b"\x00" * (SETOR - len(dados) % SETOR)
        off = len(dados) // SETOR
        dados += corpo
    else:
        dados[off * SETOR:off * SETOR + len(corpo)] = corpo
        if need < cnt:      # sobra: zera os setores que o chunk nao usa mais (ficam orfaos, como no jogo)
            dados[(off + need) * SETOR:(off + cnt) * SETOR] = b"\x00" * ((cnt - need) * SETOR)
    struct.pack_into(">I", dados, 4 * i, (off << 8) | need)
    struct.pack_into(">I", dados, SETOR + 4 * i, int(time.time()) if ts is None else ts)
    tmp = caminho + ".tmp-escrita"
    with open(tmp, "wb") as f:
        f.write(dados)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, caminho)


def gravar_chunk(mundo, dim, cx, cz, tag, nome_raiz=""):
    """Grava a Tag compound do chunk (zlib)."""
    gravar_payload(caminho_regiao(mundo, dim, cx, cz), cx, cz, zlib.compress(T.escrever(tag, nome_raiz)), 2)


def prefixo_no_mundo(mundo, prefixo):
    """Primeiro (dim, rx, rz, cx, cz) de chunk do mundo cujo NBT contem o texto '<prefixo>-' (nomes de montar_mundo), ou None."""
    alvo = (prefixo + "-").encode("utf-8")
    for dim, pasta in regioes_do_mundo(mundo):
        for nome in sorted(os.listdir(pasta)):
            m = re.match(r"^r\.(-?\d+)\.(-?\d+)\.mca$", nome)
            if not m:
                continue
            dados = _ler_arquivo(os.path.join(pasta, nome))
            for i in range(1024):
                off, cnt, _ = entrada(dados, i)
                if off == 0 or cnt == 0 or (off + cnt) * SETOR > len(dados):
                    continue
                n, comp = struct.unpack_from(">IB", dados, off * SETOR)
                blob = bytes(dados[off * SETOR + 5:off * SETOR + 4 + n])
                try:
                    raw = zlib.decompress(blob) if comp == 2 else gzip.decompress(blob)
                except Exception:
                    continue
                if alvo in raw:
                    return dim, int(m.group(1)), int(m.group(2)), i & 31, i >> 5
    return None


def mca_sha256(caminho):
    import hashlib
    with open(caminho, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()


def restaurar_entrada(caminho, cx, cz, setores, off, cnt, ts, tamanho_original):
    """Desfaz uma escrita: poe de volta os setores e a entrada da tabela e corta o arquivo ao tamanho de antes."""
    dados = _ler_arquivo(caminho)
    if len(dados) > tamanho_original:
        del dados[tamanho_original:]
    if setores is not None:
        dados[off * SETOR:off * SETOR + len(setores)] = setores
    i = idx(cx, cz)
    struct.pack_into(">I", dados, 4 * i, (off << 8) | cnt if setores is not None else 0)
    struct.pack_into(">I", dados, SETOR + 4 * i, ts if setores is not None else 0)
    with open(caminho, "wb") as f:
        f.write(dados)
        f.flush()
        os.fsync(f.fileno())


def regioes_do_mundo(mundo):
    """[(dim, pasta)] das dimensoes que tem pasta region (0 e DIM*)."""
    out = []
    if os.path.isdir(os.path.join(mundo, "region")):
        out.append((0, os.path.join(mundo, "region")))
    try:
        nomes = sorted(os.listdir(mundo))
    except OSError:
        nomes = []
    for n in nomes:
        m = re.match(r"^DIM(-?\d+)$", n)
        if m and os.path.isdir(os.path.join(mundo, n, "region")):
            out.append((int(m.group(1)), os.path.join(mundo, n, "region")))
    return sorted(out)
