#!/usr/bin/env bash
# Hoshiestar - testes isolados do Degrau C, passo 3 (chaves, configuracao por mundo, recusas, esqueleto do comando).
#
# Uso (um comando):
#   HOSHIE_LIBS=<pasta libraries/ de um servidor> bash <workspace>/src/test/porta/teste-porta.bash <workspace>
#
# Script proprio (como orcamento e paralelo): o test.sh so compila uma lista fixa de pacotes de src/main/java. Extensao .bash
# porque o .gitignore do upstream ignora *.sh. Roda so no JDK 21 (o JDK 8 so compila).
#
# O que roda, sempre com o MESMO codigo que roda no servidor (Regionizador, Nucleo, Classificador do Degrau B), sem Minecraft:
#   1. TesteListaPorMundo: leitor das listas por mundo (nome ou numero da dimensao, valor, repetidos, caixa);
#   2. TestePortaConfig: as chaves porta.*, leitura.*, gravacao.*, regioes.raio_por_mundo no hoshiestar.yml (padroes, arquivo
#      valido, valores invalidos);
#   3. TesteRecusasPorta: cada recusa do boot (vereditos, SHA-256 de jar de terceiros, raio < 1, nome inexistente so avisa) e o
#      texto de 'hoshie porta';
#   4. TesteRaioPorMundo: raio 1, 3, 4 e "mundo" no mapa de regioes; secao desconhecida suspende as regioes no raio DO MUNDO e
#      a G2 do Classificador real do B ve isso;
#   5. TesteInjecaoPorta (passo 2): as ferramentas de teste da porta sem Minecraft, rodado DUAS vezes: com
#      -Dhoshiestar.porta.teste=true (regras de gravacao, alvos armados, comando que so anota, coreografia das threads com uma
#      "carga" falsa que nunca volta) e sem a propriedade (tudo recusado: desligado = nada acontece);
#   6. TestePortaBytecode: os interruptores sao public static final; as classes nao citam o Minecraft (e, se o build rapido
#      ja foi feito, confere o mesmo nas classes dele).
# Saida 0 = tudo passou.
set -euo pipefail

W="$(cd "${1:?informe o workspace do fork}" && pwd)"
J8="${JAVA8_HOME:-/usr/lib/jvm/java-8-openjdk-amd64}"
J21="${JAVA21_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
OUT="${HOSHIE_SAIDA:-$(mktemp -d)}"
mkdir -p "$OUT"
OUT="$(cd "$OUT" && pwd)"
export LC_ALL=C.UTF-8
umask 022

jar_de() {
  local nome="$1" achado=""
  if [[ -n "${HOSHIE_LIBS:-}" && -d "${HOSHIE_LIBS}" ]]; then
    achado="$(find "$HOSHIE_LIBS" -name "$nome" -type f 2>/dev/null | head -1 || true)"
  fi
  if [[ -z "$achado" && -d "$HOME/.gradle/caches/modules-2/files-2.1" ]]; then
    achado="$(find "$HOME/.gradle/caches/modules-2/files-2.1" -name "$nome" -type f 2>/dev/null | head -1 || true)"
  fi
  [[ -n "$achado" ]] || { echo "ERRO: jar $nome nao encontrado (defina HOSHIE_LIBS=<pasta libraries/ de um servidor>)" >&2; exit 2; }
  echo "$achado"
}
CP=""
for j in asm-9.9.1.jar asm-tree-9.9.1.jar asm-analysis-9.9.1.jar asm-util-9.9.1.jar \
         log4j-api-2.0-beta9.jar log4j-core-2.0-beta9.jar RetroFuturaBootstrap-1.1.0.jar; do
  CP="$CP:$(jar_de "$j")"
done
if YAML="$(jar_de snakeyaml-1.9.jar 2>/dev/null)"; then :; else YAML="$(jar_de snakeyaml-1.21.jar)"; fi
CP="${CP#:}:$YAML"

echo "[porta] workspace: $W"
echo "[porta] saida: $OUT"
[[ -x "$J21/bin/java" ]] || { echo "ERRO: JDK 21 nao encontrado em $J21 (defina JAVA21_HOME)" >&2; exit 2; }

rm -rf "$OUT/porta-classes"; mkdir -p "$OUT/porta-classes"
# so o que NAO cita o Minecraft nem o Bukkit; o Classificador do Degrau B entra sozinho (so usa o JDK) para o teste da G2
FONTES=$( (cd "$W/src/main/java" && find io/github/crucible/util/config -name '*.java'
          ls io/github/crucible/util/HashedArrayList.java
          ls hoshiestar/Hoshiestar.java hoshiestar/api/*.java hoshiestar/config/*.java \
             hoshiestar/embutidos/*.java hoshiestar/embutidos/asm/*.java hoshiestar/vigia/IndiceDeJars.java
          ls hoshiestar/regioes/*.java
          ls hoshiestar/orcamento/*.java | grep -v -e GanchosOrcamento -e ComandoOrcamento -e FerramentasMinecraft
          ls hoshiestar/porta/*.java | grep -v -e ComandoPortaJogo -e InjecaoJogo
          ls hoshiestar/ponte21/*.java
          ls hoshiestar/paralelo/Classificador.java) \
          | sort | sed "s|^|$W/src/main/java/|")
"$J8/bin/javac" -nowarn -encoding UTF-8 -source 1.8 -target 1.8 -cp "$CP" -d "$OUT/porta-classes" \
  $FONTES "$W/src/test/java/hoshiestar/teste/Verifica.java" $(find "$W/src/test/porta/java" -name '*.java' | sort)

falhas=0
rodar() {
  local classe="$1"; shift
  if "$J21/bin/java" -cp "$OUT/porta-classes:$CP" "$classe" "$@"; then :; else falhas=$((falhas + 1)); echo "[porta] FALHOU: $classe"; fi
}
CLASSES_BUILD="$W/eclipse/cauldron/build/classes/java/main"
rodar hoshiestar.porta.TesteListaPorMundo
rm -rf "$OUT/porta-config"; mkdir -p "$OUT/porta-config"
pushd "$OUT/porta-config" > /dev/null
rodar hoshiestar.porta.TestePortaConfig "$OUT/porta-config"
rodar hoshiestar.porta.TesteRecusasPorta "$OUT/porta-config"
popd > /dev/null
rodar hoshiestar.orcamento.TesteRaioPorMundo
# passo 2: a mesma classe com e sem a propriedade (TESTE e static final: so vale uma vez por JVM)
if "$J21/bin/java" -Dhoshiestar.porta.teste=true -cp "$OUT/porta-classes:$CP" hoshiestar.porta.TesteInjecaoPorta ligado; then :; else falhas=$((falhas + 1)); echo "[porta] FALHOU: TesteInjecaoPorta (ligado)"; fi
if "$J21/bin/java" -cp "$OUT/porta-classes:$CP" hoshiestar.porta.TesteInjecaoPorta desligado; then :; else falhas=$((falhas + 1)); echo "[porta] FALHOU: TesteInjecaoPorta (desligado)"; fi
if [[ -f "$CLASSES_BUILD/net/minecraft/world/World.class" && -f "$CLASSES_BUILD/hoshiestar/porta/Porta.class" ]]; then
  rodar hoshiestar.porta.TestePortaBytecode "$OUT/porta-classes" "$CLASSES_BUILD"
else
  echo "[porta] AVISO: parte do build rapido do TestePortaBytecode PULADA ($CLASSES_BUILD sem as classes: rode o build rapido antes)"
  rodar hoshiestar.porta.TestePortaBytecode "$OUT/porta-classes"
fi
if [[ $falhas -eq 0 ]]; then echo "[porta] TODOS OS TESTES PASSARAM"; else echo "[porta] $falhas teste(s) falharam"; exit 1; fi
