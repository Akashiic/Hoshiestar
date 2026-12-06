#!/usr/bin/env bash
# Hoshiestar - testes isolados do recurso paralelo (Degrau B, passo 1: pre-requisitos sem fase; passo 5: nucleo de
# concorrencia sem Minecraft).
#
# Uso (um comando):
#   HOSHIE_LIBS=<pasta libraries/ de um servidor> bash <workspace>/src/test/paralelo/teste-paralelo.bash <workspace> [--rapido]
#
#   --rapido: os testes do nucleo (4 a 6 abaixo) rodam na dose curta (o servidor/test.sh normal passa esta opcao). Sem ela,
#   dose cheia: os testes recebem -Dhoshiestar.teste.completo=true (1 milhao de ticks por numero de threads, fatias reais
#   de 5 s, lote que dorme 20 s, 40 mil repeticoes da sonda); leva dezenas de minutos por JDK.
#
# Por que um script separado do servidor/test.sh: o test.sh so compila uma lista fixa de pacotes de src/main/java, e o
# pacote hoshiestar/paralelo nao esta nela (o mesmo caso do vigia, do medidor e do orcamento). Extensao .bash porque o
# .gitignore do upstream ignora *.sh.
#
# O que roda (JDK 21; o JDK 8 so compila), sem Minecraft:
#   1. TesteRecusas: cada recusa da secao 10 e da secao 7 do plano como funcao pura (orcamento desligado, parada, H01 no modo
#      paralelo, dimensao, classe fora da lista, world.rand, distancia de simulacao, observador, firewall, sem veredito),
#      as faixas dos valores, a ordem fixa dos motivos, o desligado;
#   2. TesteParaleloConfig (duas vezes, ligado true e false): leitura do hoshiestar.yml (ausente, valores validos, lixo,
#      chave desconhecida, secao errada, arquivo ilegivel), registro, Paralelo.LIGADO static final, criterio de nome da
#      thread de regiao, texto do comando 'hoshie paralelo';
#   3. TesteParaleloBytecode: Paralelo.LIGADO e 'static final boolean', classes do paralelo sem Minecraft e, se o build
#      rapido ja foi feito, FMLCommonHandler.getEffectiveSide com uma chamada ao paralelo e nenhum outro gancho no jogo.
#   3a. passo 3: TesteClassificador (tabela de casos da classificacao), TesteGuardas (decisao das guardas, contadores,
#      registro, invariantes), TesteColetaFatos (fatos do jogo: cada um faltando recusa, nunca fail-open) e, com
#      HOSHIE_PARALELO_DUMP, TesteBytecodeFinal (regras (a), (b), (c) da secao 2 do plano e lista permitida por metodo do
#      caminho, nas classes finais de um boot do modpack).
#   3c. passo 4: TesteJuncao (Lote, Ordenada e Juncao num mundo falso: deduplicacao do original, erro no meio, lote sujo,
#      tile quebrado depois do despacho, reentrada, emergencia, ordem independente da thread, diferencial sorteado contra o
#      tick em serie; cada caso confere a contagem de itens antes e depois).
#   3d. passo 4 (revisao, I1): TesteAdiadosJogo (os 15 pontos adiados e o callEvent, ligado e desligado) e TesteFaseJogo
#      (OrdenadaJogo de ponta a ponta: firewall falso no despacho, reconferencias, lote sujo, emergencia, politica 'parar')
#      nas classes REAIS do build rapido, sem subir o servidor. Fontes em src/test/paralelo/jogo/ (citam o Minecraft: nao
#      entram na compilacao "sem Minecraft" acima). Precisam do build rapido e de HOSHIE_LIBS (todas as bibliotecas do
#      servidor); sem eles, PULADOS com aviso. A prova deles (defeitos de proposito) e mutacoes-jogo.py, nesta pasta.
#   3e. passo 6: TesteFaseParalela (sem Minecraft: os casos do nucleo do passo 5 repetidos com FaseParalela, Lote, Juncao e
#      Guardas, ligados ao jogo so pela interface Jogo: fase vazia, cada lote uma vez, adiados no lote da propria thread,
#      cache de regiao por lote, erro, lote que dorme, pedido delegado em todas as variantes, portao com e sem o monitor do
#      gerenciador de plugins, thread de E/S de chunks, parada com e sem trabalhador preso) e TesteParaleloJogo (classes
#      REAIS do build rapido: threads de regiao ticando lotes, pedidos delegados pelos metodos do jogo, nenhum ouvinte de
#      plugin em thread de regiao, o 'parar' que nunca some, os injetar, a regra de parada com o prazo fixo de 10 s).
#      Revisao do passo 6: a operacao delegada fora do monitor do gerenciador de plugins (operacao presa nao segura a
#      parada: TesteNucleoCasos, TesteFaseParalela e, com o SimplePluginManager.disablePlugins() de verdade,
#      TesteParaleloJogo), a regra de parada chamada pelo reinicio do vigia do Spigot antes de expulsar os jogadores
#      (TesteParaleloJogo e a ordem no bytecode de RestartCommand, no TesteParaleloBytecode), o prazo unico da parada, a
#      parada antes da primeira fase e o 'injetar prender'.
#   3b. TesteCongelar (passo 2; duas vezes, com e sem -Dhoshiestar.paralelo.teste=true): a ferramenta de teste
#      'hoshie paralelo congelar <tick>' (recusa sem a propriedade, tick que ja passou, troca de pedido, congela uma vez no
#      tick pedido); o TesteParaleloBytecode confere o gancho no MinecraftServer atras de Congelar.TESTE.
#   4. TesteNucleoCasos: casos montados do nucleo com regioes falsas (estados da fase, erro injetado, lote que dorme com
#      despejo por fatia e sem interrupcao, thread que morre, pedido delegado em todas as variantes, thread estranha no
#      portao com e sem o monitor, abortar com prazo, encerrar, e os casos da revisao do passo 5: encerrar chamado por
#      thread interrompida, portao logo depois de a thread do servidor sair do monitor, abortar no meio de uma operacao;
#      e os da segunda revisao: abortar chamado por thread interrompida, thread estranha interrompida no portao, o portao
#      so abre depois de os trabalhadores sairem do item, abortar com o trabalhador no ultimo item do lote);
#   5. TesteNucleoCarga: ticks seguidos com 1 a 8 threads (cada lote exatamente uma vez, ordem interna, fase so termina com
#      todos) e caos (pedidos, erros, lotes sujos e threads estranhas ao mesmo tempo, com juncao falsa).
#   6. TesteNucleoSonda: instante sorteado com oraculo proprio (veio da revisao do passo 5): abortar, encerrar, morte de
#      thread, interrupcoes e item preso caindo no meio de pedidos, operacoes demoradas e threads estranhas no portao;
#      parte das chamadas de abortar/encerrar e das chegadas ao portao e feita por thread com interrupcao pendente.
# Saida 0 = tudo passou.
#
# A prova dos testes 4 a 6 (defeitos postos de proposito no nucleo, um de cada vez) fica em mutacoes-nucleo.py, na mesma
# pasta; e lenta e nao roda aqui.
set -euo pipefail

W="$(cd "${1:?informe o workspace do fork}" && pwd)"
shift
COMPLETO=true
for a in "$@"; do
  case "$a" in
    --rapido) COMPLETO=false ;;
    *) echo "opcao desconhecida: $a (use --rapido ou nada)" >&2; exit 2 ;;
  esac
done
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

echo "[paralelo] workspace: $W"
echo "[paralelo] saida: $OUT"

rm -rf "$OUT/paralelo-classes"; mkdir -p "$OUT/paralelo-classes"
# so o que NAO cita o Minecraft nem o Bukkit (ficam de fora os adaptadores: ComandoParaleloJogo, GanchosParalelo,
# GanchosEventos, ColetaFatosJogo, do passo 4, OrdenadaJogo e GanchosAdiados, e do passo 6, ParaleloJogo e Delegados; o
# TesteParaleloBytecode os confere no build rapido)
FONTES=$( (cd "$W/src/main/java" && find io/github/crucible/util/config -name '*.java'
          ls hoshiestar/Hoshiestar.java hoshiestar/api/*.java hoshiestar/config/*.java \
             hoshiestar/embutidos/*.java hoshiestar/embutidos/asm/*.java
          ls hoshiestar/paralelo/*.java | grep -v -e ComandoParaleloJogo -e GanchosParalelo -e GanchosEventos -e ColetaFatosJogo -e OrdenadaJogo -e GanchosAdiados -e ParaleloJogo -e Delegados) \
          | sort | sed "s|^|$W/src/main/java/|")
"$J8/bin/javac" -nowarn -encoding UTF-8 -source 1.8 -target 1.8 -cp "$CP" -d "$OUT/paralelo-classes" \
  $FONTES "$W/src/test/java/hoshiestar/teste/Verifica.java" $(find "$W/src/test/paralelo/java" -name '*.java' | sort)

falhas=0
rodar() {
  local java="$1" classe="$2" t0=$SECONDS; shift 2
  if "$java" ${JOPT:-} -cp "$OUT/paralelo-classes:$CP" "$classe" "$@"; then :; else falhas=$((falhas + 1)); echo "[paralelo] FALHOU: $classe ($java)"; fi
  echo "[paralelo] $classe ($java): $((SECONDS - t0)) s"
}
# Hoshiestar: testes rodam so no JDK 21 (o servidor roda no 21); o JDK 8 fica so como compilador (javac).
[[ -x "$J21/bin/java" ]] || { echo "ERRO: JDK 21 nao encontrado em $J21 (defina JAVA21_HOME)" >&2; exit 2; }
JDKS=("$J21/bin/java")
CLASSES_BUILD="$W/eclipse/cauldron/build/classes/java/main"
# passo 4 (revisao, I1): testes dos adaptadores do jogo, contra as classes do build rapido e as bibliotecas do servidor
JOGO=""
if [[ -f "$CLASSES_BUILD/hoshiestar/paralelo/OrdenadaJogo.class" && -n "${HOSHIE_LIBS:-}" && -d "${HOSHIE_LIBS}" ]]; then
  LIBS_JOGO="$(find "$HOSHIE_LIBS" -name '*.jar' -type f | sort | tr '\n' ':')"
  JOGO="$OUT/paralelo-jogo"
  rm -rf "$JOGO"; mkdir -p "$JOGO/classes" "$JOGO/ligado" "$JOGO/desligado"
  "$J8/bin/javac" -nowarn -encoding UTF-8 -source 1.8 -target 1.8 -cp "$CLASSES_BUILD:$LIBS_JOGO" -d "$JOGO/classes" \
    "$W/src/test/java/hoshiestar/teste/Verifica.java" $(find "$W/src/test/paralelo/jogo" -name '*.java' | sort)
  printf 'paralelo:\n  ligado: true\n' > "$JOGO/ligado/hoshiestar.yml"
  printf 'paralelo:\n  ligado: false\n' > "$JOGO/desligado/hoshiestar.yml"
fi
rodar_jogo() {
  local java="$1" pasta="$2" classe="$3" t0=$SECONDS; shift 3
  if (cd "$JOGO/$pasta" && "$java" ${JOPT_JOGO:-} -cp "$JOGO/classes:$CLASSES_BUILD:$LIBS_JOGO" "$classe" "$@"); then :; else falhas=$((falhas + 1)); echo "[paralelo] FALHOU: $classe $* ($java)"; fi
  echo "[paralelo] $classe $* ($java): $((SECONDS - t0)) s"
}
for java in "${JDKS[@]}"; do
  rodar "$java" hoshiestar.paralelo.TesteRecusas
  # passo 3: classificacao, guardas, invariantes e coleta dos fatos do jogo (funcoes puras)
  rodar "$java" hoshiestar.paralelo.TesteClassificador
  rodar "$java" hoshiestar.paralelo.TesteGuardas
  rodar "$java" hoshiestar.paralelo.TesteColetaFatos
  # passo 4: lote, sombra_ordenada e juncao num mundo falso (contagem de itens antes e depois, cada tile e cada adiado uma vez)
  rodar "$java" hoshiestar.paralelo.TesteJuncao
  # passo 3: regras de bytecode e lista permitida nas classes FINAIS (dump de um boot do modpack; fora do repositorio)
  if [[ -n "${HOSHIE_PARALELO_DUMP:-}" && -f "${HOSHIE_PARALELO_DUMP}/net/minecraft/world/World.class" ]]; then
    rodar "$java" hoshiestar.paralelo.TesteBytecodeFinal "$HOSHIE_PARALELO_DUMP" "$W/src/test/paralelo/bytecode-permitido.txt"
  else
    echo "[paralelo] AVISO: TesteBytecodeFinal PULADO (defina HOSHIE_PARALELO_DUMP=<pasta loader/ do dump das classes finais de um boot>)"
  fi
  # passo 2: ferramenta de teste 'congelar' (com e sem -Dhoshiestar.paralelo.teste=true)
  JOPT="${JOPT:-} -Dhoshiestar.paralelo.teste=true" rodar "$java" hoshiestar.paralelo.TesteCongelar true
  rodar "$java" hoshiestar.paralelo.TesteCongelar false
  for lig in true false; do
    rm -rf "$OUT/paralelo-config-$lig"; mkdir -p "$OUT/paralelo-config-$lig"
    pushd "$OUT/paralelo-config-$lig" > /dev/null
    rodar "$java" hoshiestar.paralelo.TesteParaleloConfig "$OUT/paralelo-config-$lig" "$lig"
    popd > /dev/null
  done
  if [[ -f "$CLASSES_BUILD/cpw/mods/fml/common/FMLCommonHandler.class" && -f "$CLASSES_BUILD/hoshiestar/paralelo/Paralelo.class" ]]; then
    rodar "$java" hoshiestar.paralelo.TesteParaleloBytecode "$OUT/paralelo-classes" "$CLASSES_BUILD"
  else
    echo "[paralelo] AVISO: parte do jogo do TesteParaleloBytecode PULADA ($CLASSES_BUILD nao tem as classes: rode o build rapido antes)"
    rodar "$java" hoshiestar.paralelo.TesteParaleloBytecode "$OUT/paralelo-classes"
  fi
  if [[ -n "$JOGO" ]]; then
    rodar_jogo "$java" ligado hoshiestar.paralelo.TesteAdiadosJogo true
    rodar_jogo "$java" desligado hoshiestar.paralelo.TesteAdiadosJogo false
    rodar_jogo "$java" ligado hoshiestar.paralelo.TesteFaseJogo
    # passo 6: o modo paralelo de ponta a ponta (threads de regiao, pedidos delegados pelos metodos do jogo, parada)
    JOPT_JOGO="-Dhoshiestar.paralelo.teste=true" rodar_jogo "$java" ligado hoshiestar.paralelo.TesteParaleloJogo
  else
    echo "[paralelo] AVISO: TesteAdiadosJogo e TesteFaseJogo PULADOS (precisam do build rapido em $CLASSES_BUILD e de HOSHIE_LIBS=<pasta libraries/ de um servidor>)"
  fi
  # passo 6: os casos do nucleo repetidos com as classes ligadas ao jogo por interface (FaseParalela, Lote, Juncao, Guardas)
  JOPT="${JOPT:-} -Dhoshiestar.teste.completo=$COMPLETO -Dhoshiestar.paralelo.teste=true" rodar "$java" hoshiestar.paralelo.TesteFaseParalela
  JOPT="${JOPT:-} -Dhoshiestar.teste.completo=$COMPLETO" rodar "$java" hoshiestar.paralelo.TesteNucleoCasos
  JOPT="${JOPT:-} -Dhoshiestar.teste.completo=$COMPLETO" rodar "$java" hoshiestar.paralelo.TesteNucleoCarga
  JOPT="${JOPT:-} -Dhoshiestar.teste.completo=$COMPLETO" rodar "$java" hoshiestar.paralelo.TesteNucleoSonda
done
if [[ $falhas -eq 0 ]]; then echo "[paralelo] TODOS OS TESTES PASSARAM"; else echo "[paralelo] $falhas teste(s) falharam"; exit 1; fi
