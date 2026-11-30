#!/bin/bash
# Repete os boots do metodo T* cuja foto calibrada passou de 40 ticks (N1: -45, A2: -56). Mesmo T*, mesmo mundo base.
S=/tmp/claude-0/-home-user-Hoshiestar/86b4be55-47d2-5167-8109-96ebc6889fd2/scratchpad
P=$S/degrauB/p9; C=$P/copia; R=/home/user/Hoshiestar; O=$P/t6
ANT=$S/degrauB/p2/jar-antigo.jar; FIN=$P/jar-final.jar; YML=$O/bin/yml-desligado.yml
unset JAVA_TOOL_OPTIONS
cd /
TS=$(sed 's/TSTAR=//' $O/tstar.txt)
um_boot_dif() { rot=$1; jar=$2; min=$3; ts=${4:-0}
  pgrep -f 'server.jar nogui' >/dev/null && { echo "servidor ligado, abortando"; exit 1; }
  rm -rf $C/world-test* $C/crash-reports $C/carga-bots*; cp -a $P/mundo-dif-base $C/world-test
  cp $jar $C/server.jar; cp $YML $C/hoshiestar.yml
  echo "$rot jar $(sha256sum $C/server.jar | cut -c1-16) yml $(sha256sum $C/hoshiestar.yml | cut -c1-16) $(date +%T)" >> $O/dif-boots.txt
  python3 -I $R/tools/b_roteiro.py rodar $C $O/dif $rot --ligado nao --modo medir --forcar nao --minutos $min --tstar $ts > $O/dif-$rot.log 2>&1
  echo "$rot rc=$? $(date +%T)" >> $O/dif-boots.txt
  cp $C/console.log $O/dif-$rot-console.log 2>/dev/null
  ls $C/crash-reports 2>/dev/null | wc -l | sed "s/^/$rot crash-reports: /" >> $O/dif-boots.txt
  grep -m1 "Java is" $C/console.log | cut -c1-170 | sed "s/^/$rot /" >> $O/dif-boots.txt
}
um_boot_dif N1b $ANT 10 $TS
um_boot_dif A2b $FIN 10 $TS
echo FIM > $O/dif-repetir.fim
