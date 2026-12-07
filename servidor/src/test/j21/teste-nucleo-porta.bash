#!/usr/bin/env bash
# Hoshiestar - testes do nucleo da porta (pacote hoshiestar.j21.porta, bytecode 65; Degrau C, passo 4, parte B).
#
# Uso:  bash <workspace>/src/test/j21/teste-nucleo-porta.bash <workspace>   (o test.sh chama este script: "recurso j21")
#
# Opcoes: --rapido (padrao do test.sh: bateria de estresse na dose curta, alvo 50 mil pedidos por configuracao)
#         --completo (a mao: 10^6 pedidos da bateria por configuracao de 1 a 8 threads, uma JVM por grupo de cenarios;
#         tempo medido em src/docs/porta-nucleo.md §7; ver docs/13 §13 linha 4)
# Depois do nucleo (TesteNucleoPorta) roda a bateria (BateriaPorta). O mutacoes-porta.py mede o dente dos dois.
# Roda so na JVM 21 (decisao 57). Compila as fontes de src/main/java21 do jeito do build (javac 21 --release 21,
# -Xlint:all -Werror, classpath so com a fachada 52), confere major 65 nas classes do nucleo, compila os testes
# (src/test/j21/java/hoshiestar/teste/porta21) e roda hoshiestar.teste.porta21.TesteNucleoPorta (saida 0 = passou).
# Nao precisa do server.jar (o teste-j21.bash ja prova o jar final). Saida em $HOSHIE_SAIDA/nucleo.
set -euo pipefail
W="$(cd "${1:?informe o workspace do fork}" && pwd)"
shift
DOSE=--rapido
for a in "$@"; do
  case "$a" in
    --rapido) DOSE=--rapido ;;
    --completo) DOSE=--completo ;;
    *) echo "opcao desconhecida: $a (use --rapido ou --completo)" >&2; exit 2 ;;
  esac
done
J8="${JAVA8_HOME:-/usr/lib/jvm/java-8-openjdk-amd64}"
J21="${JAVA21_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
BASE="${HOSHIE_SAIDA:-$(mktemp -d)}"
OUT="$BASE/nucleo"
export LC_ALL=C.UTF-8
unset _JAVA_OPTIONS JAVA_TOOL_OPTIONS
[[ -x "$J21/bin/javac" && -x "$J21/bin/java" ]] || { echo "[nucleo] FALHOU: JDK 21 nao encontrado em $J21" >&2; exit 1; }
rm -rf "$OUT"; mkdir -p "$OUT/ponte" "$OUT/classes" "$OUT/teste"

"$J8/bin/javac" -nowarn -encoding UTF-8 -source 1.8 -target 1.8 -d "$OUT/ponte" \
  "$W/src/main/java/hoshiestar/ponte21/Sonda21.java" "$W/src/main/java/hoshiestar/ponte21/Ponte21.java"
"$J21/bin/javac" --release 21 -proc:none -encoding UTF-8 -Xlint:all -Werror -cp "$OUT/ponte" -d "$OUT/classes" \
  $(find "$W/src/main/java21" -name '*.java' | sort)
n=0
while IFS= read -r f; do
  major=$(od -An -tu1 -j6 -N2 "$f" | awk '{print $1*256+$2}')
  [[ "$major" -eq 65 ]] || { echo "[nucleo] FALHOU: $f em bytecode $major (esperado 65)"; exit 1; }
  n=$((n + 1))
done < <(find "$OUT/classes/hoshiestar/j21/porta" -name '*.class')
[[ $n -gt 0 ]] || { echo "[nucleo] FALHOU: nenhuma classe do nucleo em hoshiestar/j21/porta"; exit 1; }
echo "[nucleo] ok     $n classe(s) do nucleo em bytecode 65 (hoshiestar/j21/porta)"
# I1 no bytecode: o nucleo nao toma trava nenhuma: nem bloco synchronized (monitorenter), nem METODO synchronized (que nao
# gera monitorenter: so a marca ACC_SYNCHRONIZED no metodo; javap -v a mostra), nem java.util.concurrent.locks, nem
# Object.wait. A bateria confere os sincronizadores so por amostra (cada conferencia passeia pelo heap): esta e a rede firme.
travas=$("$J21/bin/javap" -c -p -v $(find "$OUT/classes/hoshiestar/j21/porta" -name '*.class' | sort) \
  | grep -nE 'monitorenter|ACC_SYNCHRONIZED|java/util/concurrent/locks/|java/lang/Object\.wait' || true)
if [[ -n "$travas" ]]; then
  echo "[nucleo] FALHOU: o nucleo toma trava (I1):"; echo "$travas" | head -20; exit 1
fi
echo "[nucleo] ok     nenhum monitorenter, metodo synchronized, java.util.concurrent.locks nem Object.wait no bytecode do nucleo (I1)"

"$J21/bin/javac" --release 21 -proc:none -encoding UTF-8 -Xlint:all -Werror -cp "$OUT/classes" -d "$OUT/teste" \
  $(find "$W/src/test/j21/java/hoshiestar/teste/porta21" -name '*.java' | sort)
# timeout de seguranca: os testes de espera usam prazos curtos; se algo travar, o script falha em vez de pendurar
# -Xmn16m: geracao nova pequena. A conferencia "nenhuma trava nossa" pede ao ThreadMXBean os sincronizadores, e isso passeia
# pelo heap inteiro (lixo incluido): com a geracao nova do tamanho padrao cada chamada chegou a 100 ms e a dose cheia
# estourou o vigia; com 16 MB fica em 1 a 5 ms e plano no tempo.
JOPTS=(-Xmn16m)
timeout 300 "$J21/bin/java" "${JOPTS[@]}" -cp "$OUT/classes:$OUT/teste" hoshiestar.teste.porta21.TesteNucleoPorta
# bateria de estresse (o vigia dela derruba a JVM com saida 2 se um cenario travar); o timeout e so a segunda rede
if [[ "$DOSE" == --completo ]]; then
  # dose cheia: uma JVM por grupo (o heap e o JIT de um grupo nao pesam no seguinte)
  for grupo in carga cruzado,prazo,recuo,fila corrida pegar,remocao,cancela; do
    echo "[nucleo] bateria --completo, grupo $grupo"
    timeout 3600 "$J21/bin/java" "${JOPTS[@]}" -cp "$OUT/classes:$OUT/teste" hoshiestar.teste.porta21.BateriaPorta --completo "--so=$grupo"
  done
else
  timeout 900 "$J21/bin/java" "${JOPTS[@]}" -cp "$OUT/classes:$OUT/teste" hoshiestar.teste.porta21.BateriaPorta "$DOSE"
fi
