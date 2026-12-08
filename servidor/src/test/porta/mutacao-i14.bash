#!/usr/bin/env bash
# Hoshiestar - passo 5: mutacao a mao do I14 (a releitura do mapa nos involucros de CPS.loadChunk e de CraftWorld.loadChunk).
# Numa COPIA: tira a linha da releitura, compila so a classe mutada numa pasta de rascunho (que vai na frente do classpath) e roda
# o TesteInvolucroJogo. O teste TEM de reprovar, por ASSERCAO (uma linha FALHA que fala da releitura), e nao so por excecao;
# o fonte do workspace nao e tocado. Uso: HOSHIE_LIBS=... bash mutacao-i14.bash <workspace> <pasta-do-teste-porta-out>
# (a pasta de saida do teste-porta.bash, onde ficam porta-jogo-classes, porta-classes21 e porta-classes). Saida 0 = pega
# (ou pulada com AVISO se faltar HOSHIE_LIBS: sem os jars do jogo a classe mutada nao compila).
set -euo pipefail
W="$(cd "${1:?workspace}" && pwd)"; OUT="$(cd "${2:?pasta de saida do teste-porta}" && pwd)"
J8="${JAVA8_HOME:-/usr/lib/jvm/java-8-openjdk-amd64}"; J21="${JAVA21_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
if [[ -z "${HOSHIE_LIBS:-}" || ! -d "${HOSHIE_LIBS}" ]]; then
  echo "[mutacao-i14] AVISO: PULADA (defina HOSHIE_LIBS=<pasta libraries/ de um servidor>)"; exit 0
fi
CB="$W/eclipse/cauldron/build/classes/java/main"
R="$(mktemp -d)"; trap 'rm -rf "$R"' EXIT
LIBS=""; while IFS= read -r j; do LIBS="$LIBS:$j"; done < <(find "$HOSHIE_LIBS" -name '*.jar' -type f | sort)

mutar() {  # nome  arquivo-fonte-relativo  linha-a-tirar
  local nome="$1" rel="$2" padrao="$3" d="$R/$1"
  mkdir -p "$d/fonte/$(dirname "$rel")" "$d/classes" "$d/cwd"
  grep -v -F "$padrao" "$W/$rel" > "$d/fonte/$rel"
  [[ "$(grep -c -F "$padrao" "$d/fonte/$rel")" == 0 && "$(grep -c -F "$padrao" "$W/$rel")" -ge 1 ]] || { echo "ERRO: a linha do I14 ($nome) nao foi tirada"; exit 2; }
  "$J8/bin/javac" -nowarn -encoding UTF-8 -source 1.8 -target 1.8 -proc:none -cp "$CB$LIBS" -d "$d/classes" "$d/fonte/$rel" 2> "$d/javac.txt" || { cat "$d/javac.txt"; exit 2; }
  ( cd "$d/cwd"
    if "$J21/bin/java" -cp "$d/classes:$OUT/porta-jogo-classes:$OUT/porta-classes21:$CB$LIBS:$OUT/porta-classes" hoshiestar.porta.TesteInvolucroJogo ligado "$d/cwd" > "$d/saida.txt" 2>&1; then
      echo "[mutacao-i14] FALHOU ($nome): sem a releitura o TesteInvolucroJogo AINDA passou (o teste nao pega a mutacao)"; exit 1
    fi
    if ! grep -q "FALHA.*I14" "$d/saida.txt"; then
      echo "[mutacao-i14] FALHOU ($nome): reprovou, mas sem assercao do I14 (so por excecao solta):"; grep -m3 "FALHA\|Exception" "$d/saida.txt"; exit 1
    fi
    echo "[mutacao-i14] mutacao pega ($nome): $(grep -m1 'FALHA.*I14' "$d/saida.txt" | cut -c1-170)" )
}
mutar CPS eclipse/cauldron/src/main/java/net/minecraft/world/gen/ChunkProviderServer.java 'GanchosPorta.releia(hoshiestarT)) chunk = '
mutar CW src/main/java/org/bukkit/craftbukkit/v1_7_R4/CraftWorld.java 'GanchosPorta.releia(hoshiestarT)) chunk = '
