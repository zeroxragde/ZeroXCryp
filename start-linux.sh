#!/usr/bin/env bash
set -euo pipefail
script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
cd "$script_dir"

mode="${1:-start}"
case "$mode" in
  start|restart|stop|logs) ;;
  *) echo "Uso: ./start-linux.sh [start|restart|stop|logs]" >&2; exit 2 ;;
esac

if ! command -v docker >/dev/null 2>&1; then
  echo "No encontré Docker. Instala e inicia Docker Engine o Docker Desktop." >&2
  exit 1
fi

if [[ "$mode" == "stop" ]]; then
  docker compose down
  exit $?
fi
if [[ "$mode" == "logs" ]]; then
  docker compose logs -f app mysql
  exit $?
fi

if [[ ! -f .env ]]; then
  if ! command -v openssl >/dev/null 2>&1; then
    echo "Necesito openssl para generar los secretos iniciales de .env." >&2
    exit 1
  fi
  umask 077
  {
    printf 'MYSQL_ROOT_PASSWORD=%s\n' "$(openssl rand -base64 40 | tr '+/' '-_' | tr -d '=\n')"
    printf 'MYSQL_PASSWORD=%s\n' "$(openssl rand -base64 40 | tr '+/' '-_' | tr -d '=\n')"
    printf 'JWT_SECRET=%s\n' "$(openssl rand -base64 48 | tr '+/' '-_' | tr -d '=\n')"
    printf 'APP_PORT=8000\n'
  } > .env
  echo "Creé .env con secretos aleatorios. Guárdalo: contiene las claves de tu base de datos."
fi
if grep -q 'replace-with' .env; then
  echo "El archivo .env todavía contiene valores de ejemplo. Cambia esos secretos y vuelve a iniciar." >&2
  exit 1
fi

app_port="$(grep -E '^APP_PORT=' .env | tail -n 1 | cut -d= -f2- | tr -d '\r"' || true)"
app_port="${app_port:-8000}"

if [[ "$mode" == "restart" ]]; then
  docker compose up --build --force-recreate -d
else
  docker compose up --build -d
fi
if command -v curl >/dev/null 2>&1; then
  ready=0
  for _ in $(seq 1 60); do
    if curl --fail --silent "http://localhost:${app_port}/api/health" >/dev/null; then ready=1; break; fi
    sleep 2
  done
  if [[ "$ready" -ne 1 ]]; then
    echo "El servicio aún no respondió. Revisa los registros con: ./start-linux.sh logs" >&2
    exit 1
  fi
fi
echo "ZeroXCryp está disponible en http://localhost:${app_port}"
if command -v xdg-open >/dev/null 2>&1; then xdg-open "http://localhost:${app_port}" >/dev/null 2>&1 & fi
