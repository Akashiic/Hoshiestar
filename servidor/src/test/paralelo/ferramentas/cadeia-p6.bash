#!/usr/bin/env bash
# Roda os cenarios em cadeia: cada boot parte do mundo salvo pelo anterior (prova "o mundo religa").
S=/tmp/claude-0/-home-user-Hoshiestar/86b4be55-47d2-5167-8109-96ebc6889fd2/scratchpad
P=$S/degrauB/p6
base="$1"; shift
for c in "$@"; do
  echo "[cadeia $(date +%H:%M:%S)] $c a partir de $(basename $base)"
  python3 $P/p6_boot.py $c $base $P/mundo-$c > $P/b-$c.log 2>&1
  rc=$?
  echo "rc=$rc" >> $P/b-$c.log
  echo "[cadeia $(date +%H:%M:%S)] $c terminou com rc=$rc"
  if pgrep -f "server.jar nogui" > /dev/null; then echo "[cadeia] ha servidor ligado depois de $c: paro a cadeia (nao uso kill)"; exit 3; fi
  if [[ ! -f $P/mundo-$c/level.dat ]]; then echo "[cadeia] sem mundo salvo de $c: paro a cadeia"; exit 4; fi
  base=$P/mundo-$c
done
echo "[cadeia $(date +%H:%M:%S)] fim"
