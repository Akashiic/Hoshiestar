#!/usr/bin/env bash
# Hoshiestar - Degrau C, passo 4: compila o pacote hoshiestar.j21 (bytecode 65) com o javac 21 (--release 21).
# Chamado pela task Gradle "hoshieJ21" (build.gradle.kts), que roda antes do packageServer; as classes saem em
# <saida>/classes e entram no server.jar DEPOIS do reobf (o obfuscateJar nunca as le).
# Uso: montar.bash <workspace> <saida>      (J21_CLASSES = pastas de classes do cauldron, separadas por ':')
# O classpath de compilacao tem SO as classes de hoshiestar/ponte21 (a fachada 52): uma referencia ao Minecraft no
# pacote 65 nao compila (adaptador que cita o Minecraft e do passo 5, com SpecialSource).
set -euo pipefail
W="$1"; SAIDA="$2"
J21="${JAVA21_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
[[ -x "$J21/bin/javac" ]] || { echo "ERRO: javac 21 nao encontrado em $J21 (defina JAVA21_HOME)" >&2; exit 2; }
: "${J21_CLASSES:?J21_CLASSES vazio}"
unset _JAVA_OPTIONS JAVA_TOOL_OPTIONS
rm -rf "$SAIDA"; mkdir -p "$SAIDA/ponte21" "$SAIDA/classes"
achou=0
IFS=: read -r -a dirs <<< "$J21_CLASSES"
for d in "${dirs[@]}"; do
  if [[ -d "$d/hoshiestar/ponte21" ]]; then
    mkdir -p "$SAIDA/ponte21/hoshiestar"; cp -a "$d/hoshiestar/ponte21" "$SAIDA/ponte21/hoshiestar/"; achou=1
  fi
done
[[ $achou -eq 1 ]] || { echo "ERRO: classes hoshiestar/ponte21 nao achadas em $J21_CLASSES" >&2; exit 2; }
"$J21/bin/javac" --release 21 -proc:none -encoding UTF-8 -Xlint:all -Werror -cp "$SAIDA/ponte21" -d "$SAIDA/classes" \
  $(find "$W/src/main/java21" -name '*.java' | sort)
n=0
while IFS= read -r f; do
  major=$(od -An -tu1 -j6 -N2 "$f" | awk '{print $1*256+$2}')
  [[ "$major" -eq 65 ]] || { echo "ERRO: $f saiu em bytecode $major (esperado 65)" >&2; exit 2; }
  n=$((n + 1))
done < <(find "$SAIDA/classes" -name '*.class' | sort)
[[ $n -gt 0 ]] || { echo "ERRO: nenhuma classe 65 gerada" >&2; exit 2; }
echo "[j21] $n classe(s) em bytecode 65 em $SAIDA/classes"
