#!/usr/bin/env bash
# Hoshiestar - testes do pacote Java 21 (hoshiestar.j21, bytecode 65; Degrau C, passo 4).
#
# Uso:  bash <workspace>/src/test/j21/teste-j21.bash <workspace>      (o test.sh chama este script: "recurso j21")
#
# Roda so na JVM 21 (decisao 57); compila com o javac 21. O JDK 8 so entra para provar que o CompiladorJ8 (compilado pelo
# javac 8 nos testes de mods) continua so com API do Java 8. Exige o server.jar FINAL em <workspace>/build/distributions
# (o build.sh o faz antes do test.sh): sem ele o teste FALHA, nao pula, porque as provas sao sobre as classes que saem no jar.
#   1. compila as fontes de src/main/java21 com javac 21 --release 21 (e confere major 65) e prova que o JDK 8 nao as aceita;
#   2. compila TesteJ21 (e o CompiladorJ8) com o javac 21 e roda sobre o jar final;
#   3. prova que o CompiladorJ8 tambem compila no javac 8 (so API do Java 8).
set -euo pipefail
W="$(cd "${1:?informe o workspace do fork}" && pwd)"
J8="${JAVA8_HOME:-/usr/lib/jvm/java-8-openjdk-amd64}"
J21="${JAVA21_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
OUT="${HOSHIE_SAIDA:-$(mktemp -d)}"
mkdir -p "$OUT"
OUT="$(cd "$OUT" && pwd)"
export LC_ALL=C.UTF-8
unset _JAVA_OPTIONS JAVA_TOOL_OPTIONS
[[ -x "$J21/bin/javac" && -x "$J21/bin/java" ]] || { echo "[j21] FALHOU: JDK 21 (java e javac) nao encontrado em $J21" >&2; exit 1; }
echo "[j21] javac: $("$J21/bin/javac" -version 2>&1) ; java: $("$J21/bin/java" -version 2>&1 | head -1)"

JAR="$(ls "$W"/build/distributions/Hoshiestar-1.7.10-*-server.jar 2>/dev/null | head -1 || true)"
[[ -n "$JAR" && -f "$JAR" ]] || { echo "[j21] FALHOU: server.jar nao achado em $W/build/distributions (rode o servidor/build.sh antes: o teste prova o jar final)"; exit 1; }
echo "[j21] jar: $JAR"

rm -rf "$OUT/classes21" "$OUT/teste" "$OUT/trabalho" "$OUT/cj8-8" "$OUT/ponte"; mkdir -p "$OUT/classes21" "$OUT/teste" "$OUT/trabalho" "$OUT/cj8-8" "$OUT/ponte"

# 1. as fontes 65 compilam do jeito do build (javac 21 --release 21, classpath so com a fachada 52) e o JDK 8 as recusa
"$J8/bin/javac" -nowarn -encoding UTF-8 -source 1.8 -target 1.8 -d "$OUT/ponte" \
  "$W/src/main/java/hoshiestar/ponte21/Sonda21.java" "$W/src/main/java/hoshiestar/ponte21/Ponte21.java"
"$J21/bin/javac" --release 21 -proc:none -encoding UTF-8 -Xlint:all -Werror -cp "$OUT/ponte" -d "$OUT/classes21" \
  $(find "$W/src/main/java21" -name '*.java' | sort)
n=0
while IFS= read -r f; do
  major=$(od -An -tu1 -j6 -N2 "$f" | awk '{print $1*256+$2}')
  [[ "$major" -eq 65 ]] || { echo "[j21] FALHOU: $f em bytecode $major (esperado 65)"; exit 1; }
  n=$((n + 1))
done < <(find "$OUT/classes21" -name '*.class')
[[ $n -gt 0 ]] || { echo "[j21] FALHOU: nenhuma classe 65 compilada"; exit 1; }
echo "[j21] ok     fontes de src/main/java21: $n classe(s) em bytecode 65 (javac 21 --release 21)"
if "$J8/bin/javac" -nowarn -encoding UTF-8 -source 1.8 -target 1.8 -cp "$OUT/ponte" -d "$OUT/trabalho" $(find "$W/src/main/java21" -name '*.java') >/dev/null 2>&1; then
  echo "[j21] FALHOU: o javac 8 compilou o pacote 65 (nao devia: usa API do 21)"; exit 1
fi
echo "[j21] ok     o javac 8 recusa o pacote 65 (so o javac 21 o compila)"

# 2. o teste sobre o jar final (TesteJ21 + CompiladorJ8, compilados pelo javac 21)
"$J21/bin/javac" --release 21 -proc:none -encoding UTF-8 -Xlint:-options -d "$OUT/teste" \
  "$W/src/test/j21/java/hoshiestar/teste/TesteJ21.java" \
  "$W/src/test/mods/java/hoshiestar/teste/mods/CompiladorJ8.java"
rodou=0
"$J21/bin/java" -Dhoshie.javac21="$J21/bin/javac" -cp "$OUT/teste" hoshiestar.teste.TesteJ21 "$JAR" "$OUT/trabalho" "$W/src/main/java21" || rodou=$?

# 3. o CompiladorJ8 so usa API do Java 8
"$J8/bin/javac" -nowarn -encoding UTF-8 -source 1.8 -target 1.8 -d "$OUT/cj8-8" "$W/src/test/mods/java/hoshiestar/teste/mods/CompiladorJ8.java" \
  && echo "[j21] ok     CompiladorJ8 compila no javac 8 (so API do Java 8)" \
  || { echo "[j21] FALHOU: CompiladorJ8 nao compila no javac 8"; rodou=1; }
exit "$rodou"
