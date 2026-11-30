#!/usr/bin/env python3
"""7b (testador, trazido para o fork): monta, na copia de teste (127.0.0.1), o CONTROLE EM SERIE no chunks do spawn: base de mod (matriz de
inducao do Mekanism com energia + circuito de 2 cubos, aneis de funis, colunas funil-fornalha, canos BuildCraft) com
os comandos de tools/b_monta_mundo.py, so que num lugar novo (dentro da regiao protegida do spawn, que roda em serie).
Guarda o mundo como nova base (a base de entrada nao e tocada). Nao imprime config."""
import argparse, os, re, sys, time, shutil
AQUI = os.path.dirname(os.path.abspath(__file__))
# Uso: p7b_prep_mek.py --base-entrada <mundo> --base-saida <mundo-novo> --saida-geral <pasta>   (P7_COPIA: copia de teste; HOSHIE_JAR: jar)
_ap = argparse.ArgumentParser()
_ap.add_argument("--base-entrada", required=True)
_ap.add_argument("--base-saida", required=True)
_ap.add_argument("--saida-geral", required=True)
_a = _ap.parse_args()
os.environ["P7_SAIDA"] = os.path.abspath(_a.saida_geral)
sys.path.insert(0, AQUI)
sys.path.insert(0, os.environ.get("HOSHIE_TOOLS", "/home/user/Hoshiestar/tools"))
import p7lib as L
import p7b_fotos as PF
import carga_sintetica as cs
import b_monta_mundo as bm

r = L.r
BASE_IN = os.path.abspath(_a.base_entrada)
SAIDA_MUNDO = os.path.abspath(_a.base_saida)
AX, AZ = PF.AX, PF.AZ
bm.AX, bm.AZ = AX, AZ
bm.MX, bm.MY, bm.MZ = AX + 10, 100, AZ + 10
LIVRO = PF.LIVRO     # a mesma matriz e os mesmos 2 cubos que as fotos leem (AX+10, 100, AZ+10)
cl = L.COPIA + "/console.log"


def resp(c, espera=6):
    n = r.tamanho(cl)
    r.cmd(L.COPIA, c)
    time.sleep(espera)
    return [re.sub(r"^.*?sendRawMessage:\d+\]: ", "", l) for l in L.lido_desde(cl, n).splitlines() if "sendRawMessage" in l]


def main():
    L.preparar_copia(BASE_IN, L.yml(paralelo=False), view=L.VIEW)
    sha = r.ligar(L.A, L.COPIA, [])
    r.log("prep controle: jar %s; base de entrada %s" % (sha[:16], os.path.basename(BASE_IN)))
    rc = 2
    try:
        time.sleep(25)
        r.regras(L.COPIA)
        con = cs.Console(L.COPIA)
        ids, origem = cs.ler_ids_pipes(L.COPIA, con)
        r.log("ids dos canos (%s): %s" % (origem, ids))
        bm.base_s(ids)      # troca as constantes da carga sintetica por ids numericos (como o main do b_monta_mundo)
        A = bm.base_a(ids)
        r.log("controle em serie: %d comandos; caixa x%d..%d z%d..%d; matriz em %d,%d,%d" % (len(A.cmds), A.minx, A.maxx, A.minz, A.maxz, bm.MX, bm.MY, bm.MZ))
        n0 = r.tamanho(cl)
        for i in range(0, len(A.cmds), 40):
            r.cmd(L.COPIA, "\n".join(A.cmds[i:i + 40]))
            time.sleep(1.0)
        time.sleep(8)
        txt = L.lido_desde(cl, n0)
        r.log("setblock: 'Block placed' %d de %d; 'outside of the world' %d; 'couldn't be placed' %d" % (
            txt.count("Block placed"), len(A.cmds), txt.count("outside of the world"), txt.count("couldn't be placed")))
        time.sleep(60)
        for k in range(3):
            for l in resp(LIVRO, 6):
                if re.search(r"matriz|celula|livro|iguais|extra|soma|erro", l, re.I):
                    print("    [livro %d] %s" % (k, l[:300]), flush=True)
            time.sleep(15)
        for l in resp("hoshie regioes", 6):
            if "#" in l and "dim 0" in l:
                print("    " + l[:200], flush=True)
        n1 = r.tamanho(cl)
        r.cmd(L.COPIA, "save-all")
        r.esperar_texto(cl, "Save complete", desde=n1, limite=120, passo=2)
        time.sleep(3)
        rc = 0
    except Exception as e:  # noqa
        r.log("ERRO: %s" % e)
    ok = r.parar(L.COPIA, dumps_em=L.SAIDA)
    r.guardar(L.COPIA, SAIDA_MUNDO)
    shutil.copyfile(cl, L.SAIDA + "/prep-mek-console.log")
    r.log("mundo base 7c guardado em %s; parada limpa %s; rc %d" % (SAIDA_MUNDO, ok, rc))
    return rc


if __name__ == "__main__":
    sys.exit(main())
