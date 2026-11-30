#!/bin/bash
# Fila do teste 6 (decisao 49): boot curto do jar anterior, 4 boots do metodo T* (N=anterior, A=final), regua congelada, medianas D-62.
S=/tmp/claude-0/-home-user-Hoshiestar/86b4be55-47d2-5167-8109-96ebc6889fd2/scratchpad
P=$S/degrauB/p9; C=$P/copia; R=/home/user/Hoshiestar; O=$P/t6; F=$S/fork/Crucible/src/test/paralelo/ferramentas
ANT=$S/degrauB/p2/jar-antigo.jar; FIN=$P/jar-final.jar; YML=$O/bin/yml-desligado.yml
unset JAVA_TOOL_OPTIONS
cd /
sha256sum $ANT | cut -c1-64 > $O/jar-anterior.sha; sha256sum $FIN | cut -c1-64 > $O/jar-final.sha
grep -q c8125bf60bfc4745ef0f0072d1dd25a351802a3b60e749ba1f230e97f06701e5 $O/jar-anterior.sha || { echo "jar anterior com sha errado"; exit 1; }
grep -q e96ae8adaa3a8e2f840e7a2c006475f081ec5313c68ea635757d0d77781527c5 $O/jar-final.sha || { echo "jar final com sha errado"; exit 1; }
um_boot_dif() { # rotulo jar minutos [tstar]
  rot=$1; jar=$2; min=$3; ts=${4:-0}
  pgrep -f 'server.jar nogui' >/dev/null && { echo "servidor ligado, abortando"; exit 1; }
  rm -rf $C/world-test* $C/crash-reports $C/carga-bots*; cp -a $P/mundo-dif-base $C/world-test
  cp $jar $C/server.jar; cp $YML $C/hoshiestar.yml
  echo "$rot jar $(sha256sum $C/server.jar | cut -c1-16) yml $(sha256sum $C/hoshiestar.yml | cut -c1-16) $(date +%T)" >> $O/dif-boots.txt
  if [ "$ts" != 0 ]; then ARGS="--tstar $ts"; else ARGS=""; fi
  python3 -I $R/tools/b_roteiro.py rodar $C $O/dif $rot --ligado nao --modo medir --forcar nao --minutos $min $ARGS > $O/dif-$rot.log 2>&1
  echo "$rot rc=$? $(date +%T)" >> $O/dif-boots.txt
  cp $C/console.log $O/dif-$rot-console.log 2>/dev/null
  ls $C/crash-reports 2>/dev/null | wc -l | sed "s/^/$rot crash-reports: /" >> $O/dif-boots.txt
  grep -m1 "Java is" $C/console.log | cut -c1-170 | sed "s/^/$rot /" >> $O/dif-boots.txt
}
: > $O/dif-boots.txt
echo "== curto (jar anterior)"; date
um_boot_dif CURTO $ANT 2
TS=$(python3 -I - <<PY
import sys; sys.path.insert(0,"$R/tools")
import mundo_nbt as N
print(N.tempo_do_mundo("$P/mundo-dif-base") + 9000)
PY
)
echo "TSTAR=$TS" | tee $O/tstar.txt
echo "== N1 A1 N2 A2"; date
um_boot_dif N1 $ANT 10 $TS
um_boot_dif A1 $FIN 10 $TS
um_boot_dif N2 $ANT 10 $TS
um_boot_dif A2 $FIN 10 $TS
echo "== regua D1c D2c"; date
for rot in D1c D2c; do
  cp $YML $C/hoshiestar.yml
  python3 -I $F/b_roteiro_paralelo.py congelado $C $P/mundo-dif-base $O/dif/$rot --ticks 9000 --jar $FIN > $O/dif-$rot.log 2>&1
  echo "$rot rc=$? $(date +%T)" >> $O/dif-boots.txt
  cp $C/console.log $O/dif-$rot-console.log 2>/dev/null
done
echo "== medianas D-62 (F A A N N A, F=final, A=anterior)"; date
python3 -u $O/bin/p9_serie_d62.py $C $P/mundo-carga-base $YML $O/d62 FIN1:$FIN ANT1:$ANT ANT2:$ANT FIN2:$FIN FIN3:$FIN ANT3:$ANT > $O/d62.log 2>&1
echo FIM > $O/teste6.fim; date
