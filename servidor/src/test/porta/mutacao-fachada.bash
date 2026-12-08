#!/usr/bin/env bash
# Hoshiestar - passo 5 (rodada 2): mutacoes a mao da fachada e dos involucros que nenhum teste com porta falsa pega. Cada uma, numa
# COPIA do fonte (o workspace nao e tocado): troca um trecho, compila so a classe mutada numa pasta de rascunho (na frente do
# classpath) e roda o teste que TEM de reprovar. Uso: HOSHIE_LIBS=... bash mutacao-fachada.bash <workspace> <pasta-de-saida-do-teste-porta>
# Saida 0 = todas pegas (ou pulada com AVISO sem HOSHIE_LIBS).
set -euo pipefail
W="$(cd "${1:?workspace}" && pwd)"; OUT="$(cd "${2:?pasta de saida do teste-porta}" && pwd)"
J8="${JAVA8_HOME:-/usr/lib/jvm/java-8-openjdk-amd64}"; J21="${JAVA21_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
if [[ -z "${HOSHIE_LIBS:-}" || ! -d "${HOSHIE_LIBS}" ]]; then
  echo "[mutacao-fachada] AVISO: PULADA (defina HOSHIE_LIBS=<pasta libraries/ de um servidor>)"; exit 0
fi
CB="$W/eclipse/cauldron/build/classes/java/main"
R="$(mktemp -d)"; trap 'rm -rf "$R"' EXIT
LIBS=""; while IFS= read -r j; do LIBS="$LIBS:$j"; done < <(find "$HOSHIE_LIBS" -name '*.jar' -type f | sort)
CP=""; for j in log4j-api-2.0-beta9.jar log4j-core-2.0-beta9.jar RetroFuturaBootstrap-1.1.0.jar snakeyaml-1.9.jar snakeyaml-1.21.jar; do
  a="$(find "$HOSHIE_LIBS" -name "$j" -type f 2>/dev/null | head -1 || true)"; [[ -z "$a" ]] || CP="$CP:$a"; done
falhas=0; n=0

# nome  arquivo(relativo ao workspace)  javac(8|21)  trecho-antigo  trecho-novo  teste  [args do teste]
mutar() {
  local nome="$1" rel="$2" jv="$3" velho="$4" novo="$5" teste="$6"; shift 6
  local d="$R/$nome"; n=$((n + 1))
  mkdir -p "$d/fonte/$(dirname "$rel")" "$d/classes" "$d/cwd"
  python3 - "$W/$rel" "$d/fonte/$rel" "$velho" "$novo" <<'PY' || { echo "[mutacao-fachada] ERRO ($nome): o trecho a mutar nao existe mais (atualize a tabela)"; falhas=$((falhas + 1)); return; }
import sys, os
s = open(sys.argv[1], encoding='utf-8').read()
if sys.argv[3] not in s:
    sys.exit('trecho nao achado')
open(sys.argv[2], 'w', encoding='utf-8').write(s.replace(sys.argv[3], sys.argv[4], -1 if os.environ.get('MUTAR_TODAS') else 1))
PY
  if [[ "$jv" == 8 ]]; then
    "$J8/bin/javac" -nowarn -encoding UTF-8 -source 1.8 -target 1.8 -proc:none -cp "$CB$LIBS:$OUT/porta-classes" -d "$d/classes" "$d/fonte/$rel" 2> "$d/javac.txt" \
      || { cat "$d/javac.txt"; echo "[mutacao-fachada] ERRO ($nome): nao compilou"; falhas=$((falhas + 1)); return; }
  else
    "$J21/bin/javac" --release 21 -proc:none -nowarn -encoding UTF-8 -cp "$OUT/porta-classes21:$OUT/porta-classes$CP" -d "$d/classes" "$d/fonte/$rel" 2> "$d/javac.txt" \
      || { cat "$d/javac.txt"; echo "[mutacao-fachada] ERRO ($nome): nao compilou"; falhas=$((falhas + 1)); return; }
  fi
  local cpt="$d/classes:$OUT/porta-jogo-classes:$OUT/porta-teste21:$OUT/porta-classes21:$CB$LIBS:$OUT/porta-classes$CP"
  if ( cd "$d/cwd" && "$J21/bin/java" -cp "$cpt" "$teste" "$@" > "$d/saida.txt" 2>&1 ); then
    echo "[mutacao-fachada] FALHOU ($nome): $teste AINDA passou com a mutacao"; falhas=$((falhas + 1))
  else
    echo "[mutacao-fachada] pega ($nome): $(grep -m1 'FALHA' "$d/saida.txt" | cut -c1-150)"
  fi
}

PONTE=src/main/java21/hoshiestar/j21/porta/PontePortaImpl.java
GANCHOS=src/main/java/hoshiestar/porta/GanchosPorta.java
CIP=eclipse/cauldron/src/main/java/net/minecraftforge/common/chunkio/ChunkIOProvider.java
TF=hoshiestar.porta.TesteFachadaPorta
TE=net.minecraftforge.common.chunkio.TesteEtapa2Real

mutar traducao_sem_releia "$PONTE" 21 't.releia = b.releiaMapa();' 't.releia = false;' $TF
mutar traducao_entregue_executa "$PONTE" 21 'case ENTREGUE -> Ticket.ENTREGUE;' 'case ENTREGUE -> Ticket.EXECUTAR;' $TF
mutar identidade_es_nunca "$PONTE" 21 'return Thread.currentThread().getName().startsWith(QuemEPadrao.PREFIXO_ES);' 'return false;' $TF
mutar identidade_gerenciador_nunca "$PONTE" 21 'return g != null && Thread.holdsLock(g);' 'return false;' $TF
mutar erro_do_jogo_sem_marca "$PONTE" 21 'throw new ErroDoJogo(t);' 'throw new RuntimeException(t);' $TF
mutar unload_sem_log_dos_contadores "$PONTE" 21 'jogo.aviso("porta: mundo " + m.nome + " descarregado; contadores finais: " + foto, null);' '' $TF
MUTAR_TODAS=1 mutar gancho_atrasado_recria_mundo "$GANCHOS" 8 'if (DESCARREGADOS.contains(world)) {' 'if (false) {' $TF
mutar desligada_so_olha_naoliga "$GANCHOS" 8 'return !Porta.LIGADO || Porta.naoLiga();' 'return Porta.naoLiga();' hoshiestar.porta.TesteGanchosPorta desligado "$R/cwd-desl"
mutar cip_sem_saida "$CIP" 8 'finally { if (hoshiestarT != null) hoshiestar.porta.GanchosPorta.saida(hoshiestarT); }' 'finally { }' $TE
mutar cip_sem_vai_publicar "$CIP" 8 'hoshiestar.porta.GanchosPorta.vaiPublicar(queuedChunk.provider.worldObj, queuedChunk.x, queuedChunk.z, queuedChunk.provider.loadedChunkHashMap_KC.getValueByKey(LongHash.toLong(queuedChunk.x, queuedChunk.z)) != null);' ';' $TE
mutar cip_sem_pronto "$CIP" 8 'hoshiestar.porta.GanchosPorta.pronto(queuedChunk.provider.worldObj, queuedChunk.x, queuedChunk.z);' ';' $TE
if [[ $falhas -ne 0 ]]; then echo "[mutacao-fachada] $falhas de $n mutacao(oes) sem pegar"; exit 1; fi
echo "[mutacao-fachada] $n de $n mutacoes pegas"
