#!/bin/bash
# Fila do teste 7 (ganho): D S V P P V S D (8 boots) e depois P1 P2 P4 (esperas). Um servidor por vez.
S=/tmp/claude-0/-home-user-Hoshiestar/86b4be55-47d2-5167-8109-96ebc6889fd2/scratchpad
P=$S/degrauB/p9; O=$P/t7; C=$P/copia; BASE=$S/degrauB/p7b/teste/mundo-base-7c; JAR=$P/jar-final.jar
F=$S/fork/Crucible/src/test/paralelo/ferramentas
unset JAVA_TOOL_OPTIONS
cd /
rodar() { # cenario rotulo janelas [--jfr]
  cen=$1; rot=$2; jan=$3; shift 3
  for tent in 1 2; do
    pgrep -f 'server.jar nogui' >/dev/null && { echo "servidor ligado, abortando"; exit 1; }
    echo "$(date +%T) inicio $rot (cenario $cen, tentativa $tent)" >> $O/fila.log
    python3 -u $F/p9_ganho.py $cen --copia $C --base $BASE --jar $JAR --saida-geral $O --rotulo $rot --janelas $jan "$@" > $O/boot-$rot-t$tent.log 2>&1
    rc=$?
    echo "$(date +%T) fim $rot rc=$rc" >> $O/fila.log
    [ $rc -eq 0 ] && return 0
    [ $rc -eq 5 ] || return $rc    # 5 = boot sem as 4 elegiveis: repete uma vez; outro erro: segue sem repetir
  done
}
: > $O/fila.log
rodar D D-1 sem,com --jfr
rodar S S-1 sem --jfr
rodar V V-1 sem --jfr
rodar P P-1 sem,com --jfr
rodar P P-2 sem,com --jfr
rodar V V-2 sem --jfr
rodar S S-2 sem --jfr
rodar D D-2 sem,com --jfr
rodar P1 P1-1 com
rodar P2 P2-1 com
rodar P4 P4-1 com
echo FIM > $O/teste7.fim
