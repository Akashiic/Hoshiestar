#!/usr/bin/env python3
"""Hoshiestar - Degrau C, passo 2: CORROMPE um chunk no disco, numa COPIA de teste parada, de 3 jeitos, guardando os bytes originais.

Modos (o que a leitura do jogo vai encontrar):
  sem_level      o NBT do chunk le bem, mas nao tem a tag 'Level'
  sem_sections   tem 'Level', mas sem 'Sections'
  bytes_ruins    o setor tem cabecalho valido e lixo no meio do fluxo zlib (a descompressao falha)
Antes de mexer, guarda em --guardar (pasta):
  r.RX.RZ.cCX.cCZ.setores.bin   os setores crus (com o cabecalho de 5 bytes e o enchimento ate 4096)
  r.RX.RZ.cCX.cCZ.payload.bin   so os bytes comprimidos do chunk, como o jogo os le do disco (e o que a quarentena do passo 9 tem
                                de copiar; a comparacao e bytes iguais a este arquivo)
  r.RX.RZ.cCX.cCZ.json          modo, entrada da tabela (offset, setores, timestamp), tamanho do arquivo, SHA-256 dos dois .bin e
                                do payload depois da corrupcao
'restaurar' poe tudo de volta byte a byte (o arquivo .mca fica identico ao de antes) SE o arquivo ainda e o que a corrupcao deixou
(SHA-256 do arquivo inteiro no .json). Se mudou (o servidor rodou e gravou), restaura SO o chunk, sem cortar o arquivo nem tocar nos outros chunks.

Uso:
  corromper_chunk.py corromper <pasta-do-mundo> --chunk cx,cz --modo sem_level|sem_sections|bytes_ruins --guardar <pasta> [--dim 0]
  corromper_chunk.py restaurar <pasta-do-mundo> --chunk cx,cz --guardar <pasta> [--dim 0]
Recusa mundo fora de copia de teste e copia ligada. NAO verificado: o formato da quarentena do passo 9 (ainda nao existe).
"""
import argparse
import hashlib
import json
import os
import struct
import sys
import zlib

import porta_comum  # noqa: F401
import nbt_tipado as T
import regiao_escrita as R

MODOS = ("sem_level", "sem_sections", "bytes_ruins")


def sha(b):
    return hashlib.sha256(b).hexdigest()


def base_guarda(guardar, caminho_reg, cx, cz):
    nome = os.path.basename(caminho_reg)[:-4]      # r.X.Z
    return os.path.join(guardar, "%s.c%d.%d" % (nome, cx, cz))


def corromper(mundo, dim, cx, cz, modo, guardar):
    """Corrompe e devolve o dicionario guardado no .json. Levanta SystemExit se o chunk nao existe ou ja foi corrompido por esta ferramenta."""
    if modo not in MODOS:
        raise SystemExit("modo desconhecido: %s (use %s)" % (modo, ", ".join(MODOS)))
    R.exigir_copia_parada(mundo)
    reg = R.caminho_regiao(mundo, dim, cx, cz)
    r = R.setores_do_chunk(reg, cx, cz) if os.path.isfile(reg) else None
    if r is None:
        raise SystemExit("ERRO: o chunk %d,%d da dimensao %d nao existe em %s" % (cx, cz, dim, reg))
    setores, (off, cnt, ts) = r
    base = base_guarda(guardar, reg, cx, cz)
    if os.path.exists(base + ".json"):
        raise SystemExit("ERRO: %s.json ja existe (o chunk ja foi corrompido por esta ferramenta; use 'restaurar' antes)" % base)
    comp, payload = R.payload_do_chunk(reg, cx, cz)
    os.makedirs(guardar, exist_ok=True)
    tam = os.path.getsize(reg)
    if modo == "bytes_ruins":
        novo = bytearray(payload)
        a, b = min(12, len(novo) // 2), min(60, len(novo))
        for i in range(a, b):
            novo[i] ^= 0xFF
        novo = bytes(novo)
    else:
        raiz = R.ler_chunk(mundo, dim, cx, cz)
        if modo == "sem_level":
            raiz = T.CMP({"SemLevel": T.B(1)})
        else:
            lv = dict(raiz.valor["Level"].valor)
            lv.pop("Sections", None)
            raiz = T.CMP({"Level": T.CMP(lv)})
        novo = zlib.compress(T.escrever(raiz, ""))
        comp = 2
    with open(base + ".setores.bin", "wb") as f:
        f.write(setores)
    with open(base + ".payload.bin", "wb") as f:
        f.write(payload)
    info = {"modo": modo, "dim": dim, "cx": cx, "cz": cz, "regiao": os.path.basename(reg), "offset_setores": off, "setores": cnt,
            "timestamp": ts, "tamanho_arquivo": tam, "compressao": comp, "sha256_setores": sha(setores), "sha256_payload": sha(payload),
            "sha256_payload_depois": sha(novo)}
    with open(base + ".json", "w") as f:
        json.dump(info, f, indent=1, sort_keys=True)
    R.gravar_payload(reg, cx, cz, novo, comp, ts)
    # estado do arquivo logo depois da corrupcao: o 'restaurar' so poe os bytes de volta se o arquivo ainda for ESTE
    info["tamanho_depois"] = os.path.getsize(reg)
    info["sha256_arquivo_depois"] = R.mca_sha256(reg)
    with open(base + ".json", "w") as f:
        json.dump(info, f, indent=1, sort_keys=True)
    return info


def restaurar(mundo, dim, cx, cz, guardar):
    R.exigir_copia_parada(mundo)
    reg = R.caminho_regiao(mundo, dim, cx, cz)
    base = base_guarda(guardar, reg, cx, cz)
    info = json.load(open(base + ".json"))
    setores = open(base + ".setores.bin", "rb").read()
    if sha(setores) != info["sha256_setores"]:
        raise SystemExit("ERRO: os setores guardados nao batem com o SHA-256 do .json")
    igual = os.path.isfile(reg) and info.get("sha256_arquivo_depois") == R.mca_sha256(reg)
    if igual:
        # o arquivo e o mesmo que a corrupcao deixou: volta byte a byte (tamanho e setores de antes)
        R.restaurar_entrada(reg, cx, cz, setores, info["offset_setores"], info["setores"], info["timestamp"], info["tamanho_arquivo"])
        info["restauro"] = "exato"
    else:
        # o arquivo MUDOU depois da corrupcao (o servidor gravou outros chunks, no fim ou em setores liberados): nao corta nem
        # regrava setores antigos; so o chunk desta ferramenta volta, pelo caminho normal de gravacao (no lugar atual se couber, senao no fim)
        payload = open(base + ".payload.bin", "rb").read()
        if sha(payload) != info["sha256_payload"]:
            raise SystemExit("ERRO: o payload guardado nao bate com o SHA-256 do .json")
        R.gravar_payload(reg, cx, cz, payload, setores[4], info["timestamp"])
        info["restauro"] = "so_o_chunk (o arquivo mudou depois da corrupcao)"
    os.remove(base + ".json")
    return info


def bytes_originais(guardar, dim, cx, cz, mundo):
    """Payload comprimido original do chunk (para comparar com a copia da quarentena)."""
    reg = R.caminho_regiao(mundo, dim, cx, cz)
    return open(base_guarda(guardar, reg, cx, cz) + ".payload.bin", "rb").read()


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("acao", choices=["corromper", "restaurar"])
    ap.add_argument("mundo")
    ap.add_argument("--chunk", required=True)
    ap.add_argument("--modo")
    ap.add_argument("--guardar", required=True)
    ap.add_argument("--dim", type=int, default=0)
    a = ap.parse_args()
    cx, cz = [int(v) for v in a.chunk.split(",")]
    if a.acao == "corromper":
        if not a.modo:
            raise SystemExit("--modo e obrigatorio")
        i = corromper(a.mundo, a.dim, cx, cz, a.modo, a.guardar)
        print("chunk %d,%d (dim %d) corrompido: %s; original guardado em %s (sha256 do payload %s)" % (cx, cz, a.dim, a.modo, a.guardar, i["sha256_payload"]))
    else:
        i = restaurar(a.mundo, a.dim, cx, cz, a.guardar)
        print("chunk %d,%d (dim %d) restaurado: %s" % (cx, cz, a.dim, i["restauro"]))


if __name__ == "__main__":
    sys.exit(main())
