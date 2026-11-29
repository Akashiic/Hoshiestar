#!/usr/bin/env bash
# Roda cenarios do passo 7 em cadeia. Uso: cadeia-p7.sh "<rotulo> <cenario> [args do p7_boot.py]" ...
# Cada boot parte do mundo base (p7/mundo-base) salvo, salvo se o argumento tiver --base. Para se sobrar servidor ligado (sem kill).
S=/tmp/claude-0/-home-user-Hoshiestar/86b4be55-47d2-5167-8109-96ebc6889fd2/scratchpad
P=$S/degrauB/p7
F=$S/fork/Crucible/src/test/paralelo/ferramentas
for item in "$@"; do
  set -- $item
  rot=$1; cen=$2; shift 2
  echo "[cadeia $(date +%H:%M:%S)] $rot ($cen $*)"
  python3 -I $F/p7_boot.py $cen --rotulo $rot --saida $P/mundo-$rot "$@" > $P/b-$rot.log 2>&1
  rc=$?
  echo "rc=$rc" >> $P/b-$rot.log
  echo "[cadeia $(date +%H:%M:%S)] $rot terminou com rc=$rc"
  if pgrep -f "server.jar nogui" > /dev/null; then echo "[cadeia] ha servidor ligado depois de $rot: paro a cadeia (nao uso kill)"; exit 3; fi
done
echo "[cadeia $(date +%H:%M:%S)] fim"
