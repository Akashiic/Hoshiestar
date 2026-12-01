#!/usr/bin/env bash
# Hoshiestar - inicia o executor dos blocos do teste 8 DESTACADO: setsid + nohup, sem terminal, sobrevive ao fim desta chamada.
# Uso: p9_blocos.bash <raiz> --copia C --jar J [--alvo-h 24 --bloco-h 3 --bloco-min-h 1 --intervalo 30m --vida-h 4.25 --sobra-min 40 --bloco-inicial pasta:horas:snapshot ...]
# Rodar de novo o MESMO comando retoma (<raiz>/blocos.json). Parar entre blocos: crie o arquivo <raiz>/PARAR.
set -u
RAIZ="${1:?informe a pasta raiz}"
shift
AQUI="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
mkdir -p "$RAIZ"
RAIZ="$(cd "$RAIZ" && pwd)"
# pid reaproveitado por outro processo (depois de um reinicio do container) nao conta: so vale se a linha de comando e a de um p9_blocos.py
PID_ANTIGO="$(cat "$RAIZ/executor.pid" 2>/dev/null || true)"
if [[ -n "$PID_ANTIGO" ]] && kill -0 "$PID_ANTIGO" 2>/dev/null && tr '\0' ' ' < "/proc/$PID_ANTIGO/cmdline" 2>/dev/null | grep -q "p9_blocos.py"; then
  echo "ja ha um executor vivo nesta pasta (pid $PID_ANTIGO); nao inicio outro"
  exit 1
fi
# o `cd /` abaixo muda o que significa um caminho relativo: o python resolve --copia, --jar e --bloco-inicial a partir de P9_CWD
export P9_CWD="$PWD"
cd /
setsid -f nohup python3 -u "$AQUI/p9_blocos.py" "$RAIZ" "$@" >> "$RAIZ/executor.log" 2>&1 < /dev/null
sleep 4
echo "executor iniciado em segundo plano; pid $(cat "$RAIZ/executor.pid" 2>/dev/null || echo '?'); log: $RAIZ/executor.log; progresso: $RAIZ/progresso.txt"
