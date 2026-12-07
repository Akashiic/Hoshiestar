#!/usr/bin/env python3
"""Hoshiestar - Degrau C, passo 2 (rodada 2): TIRA, offline, as entidades VIVAS de uma dimensao de uma COPIA de teste parada,
menos as que tem nome de montagem. Serve para preparar o mundo base das execucoes "congeladas": mob andando por sorteio e a
maior fonte de diferenca entre duas execucoes (o 'Girlfriend', 'Squid', 'goblin', 'Nautilus', 'Spider' do mundo de teste).

O que conta como "viva": a entidade tem 'HealF' (EntityLivingBase.writeEntityToNBT, no fonte do fork: HealF e Health; mod que estende a
classe grava o mesmo). 'Health' sozinho NAO serve: EntityItem tambem grava 'Health' (short) e o item no chao tem de ficar.
Item no chao, orbe de XP, moldura, quadro, barco, carrinho e flecha NAO saem (item no chao entra na contagem de item). Se a entidade
tirada tem montaria ('Riding'), a montaria sai junto. Entidade dentro de tile (spawner) nao e mexida.
Fica a entidade cujo 'CustomName' comeca com algum dos --manter (prefixos de montagem, ex.: 'passo2-' ou 'marca-'): os nomes que
montar_mundo.py poe sao '<prefixo>-ent-001'.

Uso:
  limpar_vivos.py <pasta-do-mundo> [--dim 0] [--manter prefixo1,prefixo2] [--simular] [--relatorio arq.json]
Recusa mundo fora de copia de teste, copia ligada e as bases (tools/regiao_escrita.exigir_copia_parada). So reescreve os chunks em
que algo saiu; os outros nao mudam um byte. Imprime, por tipo, quantas entidades sairam (e quantas ficaram por nome).
NAO verificado: que o servidor 1.7.10 carrega o chunk reescrito sem reclamar (nao ha servidor aqui); o NBT e reescrito com os mesmos
tipos que o leitor leu (tools/nbt_tipado.py), so com a lista 'Entities' menor.
"""
import argparse
import collections
import json
import os
import re
import sys

import porta_comum  # noqa: F401
import nbt_tipado as T
import regiao_escrita as R


def eh_viva(e):
    """e e o dict de tags de uma entidade (valores Tag)."""
    return "HealF" in e


def nome_de(e):
    t = e.get("CustomName")
    return t.valor if t is not None and t.tipo == 8 else ""


def tem_nome_de_montagem(e, prefixos):
    n = nome_de(e)
    return any(p and n.startswith(p) for p in prefixos)


def chunks_da_dimensao(mundo, dim):
    """[(cx, cz)] dos chunks que existem nos arquivos de regiao da dimensao."""
    pasta = os.path.dirname(R.caminho_regiao(mundo, dim, 0, 0))
    out = []
    if not os.path.isdir(pasta):
        return out
    for nome in sorted(os.listdir(pasta)):
        m = re.match(r"^r\.(-?\d+)\.(-?\d+)\.mca$", nome)
        if not m:
            continue
        rx, rz = int(m.group(1)), int(m.group(2))
        dados = R._ler_arquivo(os.path.join(pasta, nome))
        for i in range(1024):
            off, cnt, _ = R.entrada(dados, i)
            if off and cnt:
                out.append((rx * 32 + (i % 32), rz * 32 + (i // 32)))
    return out


def limpar(mundo, dim=0, manter=(), simular=False):
    """Tira as entidades vivas sem nome de montagem. Devolve {'tirados': {tipo: n}, 'mantidos': {tipo: n}, 'chunks_mexidos': n, 'chunks_ilegiveis': n}."""
    R.exigir_copia_parada(mundo)
    tirados, mantidos = collections.Counter(), collections.Counter()
    mexidos = ilegiveis = 0
    for cx, cz in chunks_da_dimensao(mundo, dim):
        try:
            raiz = R.ler_chunk(mundo, dim, cx, cz)
        except Exception:
            ilegiveis += 1
            continue
        if raiz is None or "Level" not in raiz.valor:
            ilegiveis += 1
            continue
        lv = raiz.valor["Level"].valor
        lista = lv.get("Entities")
        if lista is None or lista.tipo != 9 or lista.valor[0] != 10:
            continue
        ficam, saem = [], 0
        for e in lista.valor[1]:
            tid = e["id"].valor if "id" in e and e["id"].tipo == 8 else "?"
            if eh_viva(e):
                if tem_nome_de_montagem(e, manter):
                    mantidos[tid] += 1
                else:
                    tirados[tid] += 1
                    saem += 1
                    continue
            ficam.append(e)
        if saem:
            mexidos += 1
            if not simular:
                lv["Entities"] = T.LST(10, ficam)
                R.gravar_chunk(mundo, dim, cx, cz, raiz)
    return {"tirados": dict(sorted(tirados.items())), "mantidos": dict(sorted(mantidos.items())),
            "chunks_mexidos": mexidos, "chunks_ilegiveis": ilegiveis, "simulado": bool(simular)}


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("mundo")
    ap.add_argument("--dim", type=int, default=0)
    ap.add_argument("--manter", default="", help="prefixos de nome de montagem que ficam (separados por virgula)")
    ap.add_argument("--simular", action="store_true", help="so conta; nao grava")
    ap.add_argument("--relatorio")
    a = ap.parse_args()
    rel = limpar(a.mundo, a.dim, [p for p in a.manter.split(",") if p], a.simular)
    txt = json.dumps(rel, indent=1, sort_keys=True)
    if a.relatorio:
        open(a.relatorio, "w").write(txt + "\n")
    print(txt)
    return 0


if __name__ == "__main__":
    sys.exit(main())
