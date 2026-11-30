#!/usr/bin/env python3
"""jar_classes.py <jar-A> <jar-B> [--javap] [--ignorar REGEX] [--saida ARQ]

Compara dois server.jar do Hoshiestar entrada a entrada, pelo SHA-256 do conteudo (ignora data e ordem do zip).
- As classes do Minecraft com patch NAO sao entradas soltas: estao dentro de binpatches.pack.lzma (LZMA "alone" de um
  arquivo pack200 com os .binpatch). Se essa entrada difere, o script a abre nos dois jars (lzma do Python + unpack200 do
  JDK 8) e compara os .binpatch um a um.
- --javap: para cada .class diferente presente nos dois, compara 'javap -c -p' normalizado (sem indices do pool de
  constantes e sem numeros de instrucao), que ignora nomes de depuracao e ordem do pool. Classe que so difere nos bytes
  sai como 'DIF-SO-BYTES'; com codigo diferente, 'DIF-CODIGO'.
Saida 0 = nenhuma diferenca (fora das que casam com --ignorar), ou, com --javap, so 'DIF-SO-BYTES' em .class.
Saida 1 = alguma diferenca que conta. Saida 2 = erro de uso ou ferramenta ausente.
So le os jars; escreve so em pasta temporaria (apagada no fim) e no --saida."""
import argparse
import hashlib
import lzma
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

UNPACK200 = os.environ.get("UNPACK200", "/usr/lib/jvm/java-8-openjdk-amd64/bin/unpack200")
JAVAP = os.environ.get("JAVAP", "/usr/lib/jvm/java-21-openjdk-amd64/bin/javap")
BP = "binpatches.pack.lzma"


def mapa_zip(caminho):
    with zipfile.ZipFile(caminho) as z:
        return {i.filename: hashlib.sha256(z.read(i)).hexdigest() for i in z.infolist() if not i.is_dir()}


def comparar(a, b):
    so_a = sorted(set(a) - set(b))
    so_b = sorted(set(b) - set(a))
    dif = sorted(k for k in set(a) & set(b) if a[k] != b[k])
    return so_a, so_b, dif


def abrir_binpatches(jar, pasta):
    with zipfile.ZipFile(jar) as z:
        dados = z.read(BP)
    pack = os.path.join(pasta, "binpatches.pack")
    with open(pack, "wb") as f:
        f.write(lzma.decompress(dados, format=lzma.FORMAT_ALONE))
    saida = os.path.join(pasta, "binpatches.jar")
    subprocess.run([UNPACK200, pack, saida], check=True)
    return saida


def javap_normalizado(jar, entrada):
    nome = entrada[:-len(".class")].replace("/", ".")
    r = subprocess.run([JAVAP, "-c", "-p", "-cp", jar, nome], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                       universal_newlines=True)
    linhas = []
    for l in r.stdout.splitlines():
        l = re.sub(r"#\d+(,\d+)?", "", l)       # indices do pool de constantes
        l = re.sub(r"^\s+\d+: ", "  ", l)       # numero da instrucao
        linhas.append(l.rstrip())
    return linhas


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("a")
    ap.add_argument("b")
    ap.add_argument("--javap", action="store_true")
    ap.add_argument("--ignorar", default=None, help="regex de entradas que nao contam (ex.: '^META-INF/MANIFEST.MF$')")
    ap.add_argument("--saida")
    x = ap.parse_args()
    for f in (UNPACK200, JAVAP):
        if not os.access(f, os.X_OK):
            print("ERRO: ferramenta ausente: " + f)
            return 2
    ign = re.compile(x.ignorar) if x.ignorar else None
    out = []
    conta = 0
    a, b = mapa_zip(x.a), mapa_zip(x.b)
    so_a, so_b, dif = comparar(a, b)
    tmp = tempfile.mkdtemp(prefix="jar_classes_")
    try:
        for k in so_a:
            out.append("SO_A " + k)
        for k in so_b:
            out.append("SO_B " + k)
        for k in dif:
            if k == BP:
                continue
            if x.javap and k.endswith(".class"):
                la, lb = javap_normalizado(x.a, k), javap_normalizado(x.b, k)
                out.append(("DIF-SO-BYTES " if la == lb else "DIF-CODIGO ") + k)
            else:
                out.append("DIF " + k)
        if BP in dif:
            pa, pb = os.path.join(tmp, "a"), os.path.join(tmp, "b")
            os.makedirs(pa)
            os.makedirs(pb)
            ba, bb = mapa_zip(abrir_binpatches(x.a, pa)), mapa_zip(abrir_binpatches(x.b, pb))
            s1, s2, d = comparar(ba, bb)
            out.append("DIF %s (aberto: %d .binpatch so em A, %d so em B, %d diferentes)" % (BP, len(s1), len(s2), len(d)))
            out += ["  SO_A " + k for k in s1] + ["  SO_B " + k for k in s2] + ["  DIF " + k for k in d]
        for l in out:
            nome = l.strip().split(" ", 1)[1].split(" (")[0]
            if l.startswith("  "):
                continue   # detalhe do binpatches: ja contado na linha DIF do binpatches
            if ign and ign.search(nome):
                continue
            if l.startswith("DIF-SO-BYTES "):
                continue
            conta += 1
        out.append("RESUMO entradas A=%d B=%d so_A=%d so_B=%d diferentes=%d que_contam=%d" % (
            len(a), len(b), len(so_a), len(so_b), len(dif), conta))
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    texto = "\n".join(out) + "\n"
    if x.saida:
        with open(x.saida, "w") as f:
            f.write(texto)
    sys.stdout.write(texto)
    return 1 if conta else 0


if __name__ == "__main__":
    sys.exit(main())
