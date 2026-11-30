#!/usr/bin/env bash
# Hoshiestar - inicia o driver do teste 8 (24 h) DESTACADO: setsid + nohup, sem terminal, sobrevive ao fim desta chamada.
# Uso: p8_iniciar.bash <pasta-de-saida> [argumentos do p8_24h.py: --jar --copia --base --duracao ...]
# Rodar de novo o MESMO comando retoma (estado.json). Parar com 'stop': crie o arquivo <pasta-de-saida>/PARAR.
set -u
SAIDA="${1:?informe a pasta de saida}"
shift
AQUI="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
mkdir -p "$SAIDA"
SAIDA="$(cd "$SAIDA" && pwd)"
if [[ -f "$SAIDA/driver.pid" ]] && kill -0 "$(cat "$SAIDA/driver.pid")" 2>/dev/null; then
  echo "ja ha um driver vivo nesta pasta (pid $(cat "$SAIDA/driver.pid")); nao inicio outro"
  exit 1
fi
cd /
setsid -f nohup python3 -u "$AQUI/p8_24h.py" "$SAIDA" "$@" >> "$SAIDA/driver.log" 2>&1 < /dev/null
sleep 4
echo "driver iniciado em segundo plano; pid $(cat "$SAIDA/driver.pid" 2>/dev/null || echo '?'); log: $SAIDA/driver.log; progresso: $SAIDA/progresso.txt"
