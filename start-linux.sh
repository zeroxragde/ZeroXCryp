#!/usr/bin/env bash
set -euo pipefail

script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
cd "$script_dir"

ENV_FILE=".env"
VENV_DIR=".venv"
VENV_PY="${VENV_DIR}/bin/python"
REQ_FILE="api/requirements.txt"
REQ_STAMP="${VENV_DIR}/.requirements.sha256"
DATA_DIR="data"
PID_FILE="${DATA_DIR}/zeroxcryp.pid"
LOG_FILE="${DATA_DIR}/zeroxcryp.log"

APP_HOST="127.0.0.1"
APP_PORT="8000"
HEALTH_HOST="127.0.0.1"
NO_BROWSER=0

usage() {
  cat <<'EOF'
Uso: ./start-linux.sh [comando] [opciones]

Comandos:
  start      Inicia ZeroXCryp en segundo plano con nohup y espera /api/health (por defecto)
  run        Inicia ZeroXCryp en primer plano (ideal para servidor o systemd)
  stop       Detiene el proceso y sus hijos limpiamente y borra data/zeroxcryp.pid
  restart    Ejecuta stop seguido de start
  status     Muestra si esta activo, el PID y el resultado de /api/health
  logs       Muestra tail -n 60 -f data/zeroxcryp.log
  admin      Ejecuta .venv/bin/python scripts/admin_cli.py
  schema     Ejecuta .venv/bin/python scripts/admin_cli.py --apply-schema

Opciones:
  --no-browser  No intenta abrir el navegador con xdg-open al iniciar
  -h, --help    Muestra esta ayuda
EOF
}

require_python3() {
  if ! command -v python3 >/dev/null 2>&1; then
    echo "No encontre python3. En Debian/Ubuntu instala con:" >&2
    echo "  sudo apt update && sudo apt install -y python3 python3-venv python3-pip" >&2
    exit 1
  fi
  if ! python3 -c 'import sys; raise SystemExit(0 if sys.version_info >= (3, 10) else 1)' >/dev/null 2>&1; then
    local py_ver
    py_ver="$(python3 -c 'import sys; print(".".join(map(str, sys.version_info[:3])))' 2>/dev/null || echo "desconocida")"
    echo "Se requiere Python 3.10 o superior (encontrado: ${py_ver})." >&2
    exit 1
  fi
}

print_venv_apt_hint() {
  echo "Falta el soporte de venv o pip para Python 3. En Debian/Ubuntu instala con:" >&2
  echo "  sudo apt update && sudo apt install -y python3-venv python3-pip" >&2
}

ensure_env() {
  require_python3
  if [[ ! -f "$ENV_FILE" ]]; then
    umask 077
    python3 - "$ENV_FILE" <<'PY'
import secrets
import sys
from pathlib import Path

env_path = Path(sys.argv[1])
lines = [
    "# Configuracion MySQL para ejecucion nativa en Linux (sin Docker)",
    "MYSQL_HOST=replace-with-mysql-host",
    "MYSQL_PORT=3306",
    "MYSQL_DATABASE=zeroxcryp",
    "MYSQL_USER=replace-with-mysql-user",
    "MYSQL_PASSWORD=replace-with-mysql-password",
    "",
    "# Secretos generados automaticamente (guardalos de forma segura)",
    f"JWT_SECRET={secrets.token_urlsafe(36)}",
    f"VAULT_MASTER_KEY={secrets.token_urlsafe(36)}",
    f"APP_API_TOKEN={secrets.token_urlsafe(36)}",
    "",
    "APP_HOST=127.0.0.1",
    "APP_PORT=8000",
    "",
]
env_path.write_text("\n".join(lines), encoding="utf-8")
PY
    echo "Cree ${ENV_FILE} con JWT_SECRET, VAULT_MASTER_KEY y APP_API_TOKEN aleatorios."
    echo "Configura MYSQL_HOST, MYSQL_USER y MYSQL_PASSWORD en ${ENV_FILE} y vuelve a iniciar." >&2
    exit 1
  fi

  python3 - "$ENV_FILE" <<'PY'
import sys
from pathlib import Path

env_path = Path(sys.argv[1])
values = {}
for raw_line in env_path.read_text(encoding="utf-8", errors="ignore").splitlines():
    line = raw_line.strip()
    if not line or line.startswith("#") or "=" not in line:
        continue
    key, value = line.split("=", 1)
    key = key.strip()
    value = value.strip()
    if len(value) >= 2 and value[0] == value[-1] and value[0] in ("'", '"'):
        value = value[1:-1]
    if key:
        values[key] = value

missing = []
placeholders = []
for key in ("MYSQL_HOST", "MYSQL_USER", "MYSQL_PASSWORD"):
    val = values.get(key, "")
    if not val:
        missing.append(key)
    elif "replace-with" in val.lower():
        placeholders.append(key)

for key in ("JWT_SECRET", "VAULT_MASTER_KEY", "APP_API_TOKEN"):
    val = values.get(key, "")
    if val and "replace-with" in val.lower():
        placeholders.append(key)

if missing:
    print(
        f"Faltan variables obligatorias en {env_path}: {', '.join(missing)}.",
        file=sys.stderr,
    )
if placeholders:
    print(
        f"Hay valores de ejemplo (replace-with) en {env_path}: {', '.join(placeholders)}.",
        file=sys.stderr,
    )
if missing or placeholders:
    print(
        "Actualiza esas variables en .env antes de iniciar (sus valores no se muestran).",
        file=sys.stderr,
    )
    raise SystemExit(1)
PY
}

load_app_config() {
  APP_HOST="127.0.0.1"
  APP_PORT="8000"
  if [[ -f "$ENV_FILE" ]] && command -v python3 >/dev/null 2>&1; then
    local cfg_host cfg_port
    read -r cfg_host cfg_port < <(
      python3 - "$ENV_FILE" <<'PY'
import sys
from pathlib import Path

env_path = Path(sys.argv[1])
values = {}
for raw_line in env_path.read_text(encoding="utf-8", errors="ignore").splitlines():
    line = raw_line.strip()
    if not line or line.startswith("#") or "=" not in line:
        continue
    key, value = line.split("=", 1)
    key = key.strip()
    value = value.strip()
    if len(value) >= 2 and value[0] == value[-1] and value[0] in ("'", '"'):
        value = value[1:-1]
    if key:
        values[key] = value

host = (values.get("APP_HOST") or "127.0.0.1").strip() or "127.0.0.1"
port = (values.get("APP_PORT") or "8000").strip() or "8000"
print(host, port)
PY
    ) || true
    [[ -n "${cfg_host:-}" ]] && APP_HOST="${cfg_host%$'\r'}"
    [[ -n "${cfg_port:-}" ]] && APP_PORT="${cfg_port%$'\r'}"
  fi

  if ! [[ "$APP_PORT" =~ ^[0-9]+$ ]] || (( APP_PORT < 1 || APP_PORT > 65535 )); then
    echo "APP_PORT invalido en ${ENV_FILE}. Debe ser un numero entre 1 y 65535." >&2
    exit 1
  fi

  HEALTH_HOST="$APP_HOST"
  if [[ "$HEALTH_HOST" == "0.0.0.0" || "$HEALTH_HOST" == "::" || "$HEALTH_HOST" == "[::]" ]]; then
    HEALTH_HOST="127.0.0.1"
  fi
}

ensure_venv() {
  require_python3

  local need_create=0
  if [[ ! -x "$VENV_PY" ]]; then
    need_create=1
  elif ! "$VENV_PY" -c 'import sys; raise SystemExit(0 if sys.version_info >= (3, 10) else 1)' >/dev/null 2>&1; then
    need_create=1
  fi

  if [[ "$need_create" -eq 1 ]]; then
    if ! python3 -c 'import venv, ensurepip' >/dev/null 2>&1; then
      print_venv_apt_hint
      exit 1
    fi
    echo "Creando entorno virtual ${VENV_DIR}..."
    if ! python3 -m venv "$VENV_DIR"; then
      print_venv_apt_hint
      exit 1
    fi
  fi

  if ! "$VENV_PY" -m pip --version >/dev/null 2>&1; then
    print_venv_apt_hint
    echo "Si ya existe una carpeta ${VENV_DIR} incompleta, eliminala (rm -rf ${VENV_DIR}) y reintenta." >&2
    exit 1
  fi

  local current_hash=""
  local saved_hash=""
  local need_install=0

  current_hash="$("$VENV_PY" - "$REQ_FILE" <<'PY'
import hashlib
import sys
from pathlib import Path

p = Path(sys.argv[1])
print(hashlib.sha256(p.read_bytes()).hexdigest())
PY
  )"
  current_hash="${current_hash//$'\r'/}"

  if [[ -f "$REQ_STAMP" ]]; then
    saved_hash="$(tr -d '[:space:]' < "$REQ_STAMP" || true)"
  fi

  if [[ "$current_hash" != "$saved_hash" ]]; then
    need_install=1
  elif ! "$VENV_PY" -c 'import fastapi, uvicorn, mysql.connector, argon2, jose, cryptography, email_validator' >/dev/null 2>&1; then
    need_install=1
  fi

  if [[ "$need_install" -eq 1 ]]; then
    echo "Instalando dependencias de ${REQ_FILE} en ${VENV_DIR}..."
    "$VENV_PY" -m pip install -r "$REQ_FILE"
    printf '%s\n' "$current_hash" > "$REQ_STAMP"
  fi
}

read_pid_file() {
  if [[ -f "$PID_FILE" ]]; then
    local raw
    raw="$(tr -d '[:space:]' < "$PID_FILE" || true)"
    if [[ "$raw" =~ ^[0-9]+$ ]]; then
      printf '%s' "$raw"
    fi
  fi
}

is_pid_alive() {
  local pid="${1:-}"
  [[ "$pid" =~ ^[0-9]+$ ]] && kill -0 "$pid" 2>/dev/null
}

is_zeroxcryp_pid() {
  local pid="${1:-}"
  is_pid_alive "$pid" || return 1
  if [[ -r "/proc/${pid}/cmdline" ]]; then
    local cmdline
    cmdline="$(tr '\0' ' ' < "/proc/${pid}/cmdline" 2>/dev/null || true)"
    if [[ "$cmdline" == *"uvicorn"* && "$cmdline" == *"api.main:app"* ]]; then
      return 0
    fi
    return 1
  fi
  return 0
}

find_orphan_pids() {
  if [[ ! -d /proc ]]; then
    return 0
  fi
  python3 - "$script_dir" "$$" <<'PY'
import os
import sys
from pathlib import Path

repo_dir = os.path.realpath(sys.argv[1])
self_pid = int(sys.argv[2])
proc = Path("/proc")
for entry in proc.iterdir():
    if not entry.name.isdigit():
        continue
    pid = int(entry.name)
    if pid == self_pid:
        continue
    try:
        cmdline = (entry / "cmdline").read_bytes().replace(b"\x00", b" ").decode("utf-8", "ignore")
        if "uvicorn" not in cmdline or "api.main:app" not in cmdline:
            continue
        cwd = os.path.realpath(entry / "cwd")
        if cwd == repo_dir:
            print(pid)
    except OSError:
        continue
PY
}

collect_descendants() {
  local root_pid="$1"
  if command -v python3 >/dev/null 2>&1 && [[ -d /proc ]]; then
    python3 - "$root_pid" <<'PY'
import sys
from pathlib import Path

root = int(sys.argv[1])
children: dict[int, list[int]] = {}
for entry in Path("/proc").iterdir():
    if not entry.name.isdigit():
        continue
    try:
        stat_txt = (entry / "stat").read_text(encoding="utf-8", errors="ignore")
        rparen = stat_txt.rfind(")")
        if rparen == -1:
            continue
        fields = stat_txt[rparen + 2 :].split()
        ppid = int(fields[1])
        pid = int(entry.name)
        children.setdefault(ppid, []).append(pid)
    except (OSError, IndexError, ValueError):
        continue

ordered: list[int] = []
def walk(pid: int) -> None:
    for child in children.get(pid, []):
        walk(child)
        ordered.append(child)

walk(root)
for pid in ordered:
    print(pid)
PY
    return 0
  fi
  if command -v pgrep >/dev/null 2>&1; then
    local child
    while read -r child; do
      [[ -n "$child" ]] || continue
      collect_descendants "$child"
      printf '%s\n' "$child"
    done < <(pgrep -P "$root_pid" 2>/dev/null || true)
  fi
}

is_port_busy() {
  local host="$1"
  local port="$2"
  if command -v ss >/dev/null 2>&1; then
    if ss -tlnH 2>/dev/null | awk '{print $4}' | grep -Eq "(:|\\])${port}\$"; then
      return 0
    fi
  fi
  if command -v python3 >/dev/null 2>&1; then
    if python3 - "$host" "$port" <<'PY'
import socket
import sys
from pathlib import Path

host = sys.argv[1]
port = int(sys.argv[2])
target_hex = f"{port:04X}"

# Active TCP listener check via /proc/net (avoids TIME_WAIT false positives)
for proc_file in ("/proc/net/tcp", "/proc/net/tcp6"):
    p = Path(proc_file)
    if not p.is_file():
        continue
    try:
        for line in p.read_text(encoding="utf-8", errors="ignore").splitlines()[1:]:
            parts = line.split()
            if len(parts) >= 4 and parts[3] == "0A":
                local_port = parts[1].rsplit(":", 1)[-1].upper()
                if local_port == target_hex:
                    raise SystemExit(0)
    except OSError:
        pass

# Fallback active connection probe
try:
    with socket.create_connection((host, port), timeout=0.4):
        raise SystemExit(0)
except OSError:
    raise SystemExit(1)
PY
    then
      return 0
    fi
    return 1
  fi
  return 1
}

port_listener_info() {
  local port="$1"
  if command -v ss >/dev/null 2>&1; then
    ss -tlnpH 2>/dev/null | awk -v p=":${port}" '$4 ~ p"$" {print}' | head -n 1 || true
  fi
}

http_health_code() {
  local url="http://${HEALTH_HOST}:${APP_PORT}/api/health"
  if command -v python3 >/dev/null 2>&1; then
    python3 - "$url" <<'PY'
import sys
import urllib.error
import urllib.request

try:
    with urllib.request.urlopen(sys.argv[1], timeout=3) as resp:
        print(resp.status)
except urllib.error.HTTPError as exc:
    print(exc.code)
except Exception:
    print("000")
PY
    return 0
  fi
  if command -v curl >/dev/null 2>&1; then
    curl --silent --output /dev/null --max-time 3 --write-out "%{http_code}" "$url" 2>/dev/null || echo "000"
    return 0
  fi
  echo "000"
}

http_health_body() {
  local url="http://${HEALTH_HOST}:${APP_PORT}/api/health"
  if command -v python3 >/dev/null 2>&1; then
    python3 - "$url" <<'PY'
import sys
import urllib.error
import urllib.request

try:
    with urllib.request.urlopen(sys.argv[1], timeout=3) as resp:
        print(resp.read().decode("utf-8", errors="ignore").strip())
except urllib.error.HTTPError as exc:
    print(exc.read().decode("utf-8", errors="ignore").strip())
except Exception:
    pass
PY
    return 0
  fi
  if command -v curl >/dev/null 2>&1; then
    curl --silent --max-time 3 "$url" 2>/dev/null || true
  fi
}

open_browser() {
  local url="$1"
  if [[ "$NO_BROWSER" -eq 1 ]]; then
    return 0
  fi
  if [[ -n "${DISPLAY:-}" || -n "${WAYLAND_DISPLAY:-}" ]]; then
    if command -v xdg-open >/dev/null 2>&1; then
      xdg-open "$url" >/dev/null 2>&1 &
    fi
  fi
}

stop_pid_tree() {
  local target_pid="$1"
  local -a pids=()
  local child
  while read -r child; do
    [[ -n "$child" ]] && pids+=("$child")
  done < <(collect_descendants "$target_pid" || true)
  pids+=("$target_pid")

  local p
  for p in "${pids[@]}"; do
    if is_pid_alive "$p"; then
      kill -TERM "$p" 2>/dev/null || true
    fi
  done

  local attempt
  for attempt in $(seq 1 20); do
    local still_alive=0
    for p in "${pids[@]}"; do
      if is_pid_alive "$p"; then
        still_alive=1
        break
      fi
    done
    if [[ "$still_alive" -eq 0 ]]; then
      return 0
    fi
    sleep 0.5
  done

  for p in "${pids[@]}"; do
    if is_pid_alive "$p"; then
      kill -KILL "$p" 2>/dev/null || true
    fi
  done
  sleep 0.2
}

do_stop() {
  load_app_config
  local stopped_any=0
  local pid=""

  if [[ -f "$PID_FILE" ]]; then
    pid="$(read_pid_file)"
    if [[ -n "$pid" ]]; then
      if is_zeroxcryp_pid "$pid"; then
        stop_pid_tree "$pid"
        echo "ZeroXCryp detenido (PID ${pid})."
        stopped_any=1
      elif is_pid_alive "$pid"; then
        echo "Advertencia: el PID ${pid} en ${PID_FILE} no parece pertenecer a ZeroXCryp; se elimina el archivo PID sin detener ese proceso." >&2
      else
        echo "El proceso registrado (PID ${pid}) ya no estaba activo."
      fi
    fi
    rm -f "$PID_FILE"
  fi

  local orphan_pid
  while read -r orphan_pid; do
    [[ -n "$orphan_pid" ]] || continue
    if is_zeroxcryp_pid "$orphan_pid"; then
      stop_pid_tree "$orphan_pid"
      echo "Proceso ZeroXCryp detenido (PID ${orphan_pid})."
      stopped_any=1
    fi
  done < <(find_orphan_pids || true)

  if is_port_busy "$HEALTH_HOST" "$APP_PORT"; then
    local info
    info="$(port_listener_info "$APP_PORT")"
    echo "Advertencia: el puerto ${APP_PORT} sigue ocupado tras detener ZeroXCryp." >&2
    [[ -n "$info" ]] && echo "  ${info}" >&2
    return 1
  fi

  if [[ "$stopped_any" -eq 0 ]]; then
    echo "ZeroXCryp no esta en ejecucion."
  fi
}

check_single_instance_before_start() {
  local pid=""
  if [[ -f "$PID_FILE" ]]; then
    pid="$(read_pid_file)"
    if [[ -n "$pid" ]] && is_zeroxcryp_pid "$pid"; then
      local code
      code="$(http_health_code)"
      if [[ "$code" == "200" ]]; then
        echo "ZeroXCryp ya esta en ejecucion (PID ${pid}) en http://${HEALTH_HOST}:${APP_PORT}"
        open_browser "http://${HEALTH_HOST}:${APP_PORT}"
        return 10
      fi
      echo "Ya existe una instancia activa de ZeroXCryp (PID ${pid}), pero /api/health responde HTTP ${code}." >&2
      echo "Usa './start-linux.sh status', './start-linux.sh logs' o './start-linux.sh stop'." >&2
      return 1
    fi
    rm -f "$PID_FILE"
  fi

  if is_port_busy "$HEALTH_HOST" "$APP_PORT"; then
    local info
    info="$(port_listener_info "$APP_PORT")"
    echo "El puerto ${APP_PORT} ya esta en uso. No se iniciara una segunda instancia." >&2
    [[ -n "$info" ]] && echo "  ${info}" >&2
    return 1
  fi
  return 0
}

do_start() {
  ensure_env
  load_app_config

  local check_rc=0
  check_single_instance_before_start || check_rc=$?
  if [[ "$check_rc" -eq 10 ]]; then
    return 0
  elif [[ "$check_rc" -ne 0 ]]; then
    return 1
  fi

  ensure_venv
  mkdir -p "$DATA_DIR"

  echo "Iniciando ZeroXCryp en segundo plano (${APP_HOST}:${APP_PORT})..."
  nohup "$VENV_PY" -m uvicorn api.main:app --host "$APP_HOST" --port "$APP_PORT" >> "$LOG_FILE" 2>&1 < /dev/null &
  local app_pid=$!
  printf '%s\n' "$app_pid" > "$PID_FILE"

  echo "Esperando a /api/health en http://${HEALTH_HOST}:${APP_PORT}/api/health ..."
  local last_code="000"
  local attempt
  for attempt in $(seq 1 15); do
    last_code="$(http_health_code)"
    if [[ "$last_code" == "200" ]]; then
      echo "ZeroXCryp esta disponible en http://${HEALTH_HOST}:${APP_PORT} (PID ${app_pid})."
      if [[ "$APP_HOST" == "0.0.0.0" ]]; then
        echo "Escuchando en todas las interfaces (0.0.0.0:${APP_PORT})."
      fi
      open_browser "http://${HEALTH_HOST}:${APP_PORT}"
      return 0
    fi
    if ! is_pid_alive "$app_pid"; then
      echo "El servidor se detuvo inesperadamente durante el arranque. Ultimas lineas de ${LOG_FILE}:" >&2
      if [[ -f "$LOG_FILE" ]]; then
        tail -n 30 "$LOG_FILE" >&2 || true
      fi
      rm -f "$PID_FILE"
      return 1
    fi
    sleep 2
  done

  if [[ "$last_code" == "503" ]]; then
    echo "La API arranco en http://${HEALTH_HOST}:${APP_PORT} (PID ${app_pid}), pero no pudo conectar a MySQL." >&2
    echo "Verifica que el servicio MySQL este activo, aplica el esquema con './start-linux.sh schema' y revisa MYSQL_HOST/MYSQL_PORT/MYSQL_DATABASE/MYSQL_USER/MYSQL_PASSWORD en .env." >&2
  else
    echo "La API no respondio HTTP 200 en /api/health (ultimo codigo: ${last_code}). Revisa los logs con: ./start-linux.sh logs" >&2
  fi
  return 1
}

do_run() {
  ensure_env
  load_app_config

  local check_rc=0
  check_single_instance_before_start || check_rc=$?
  if [[ "$check_rc" -eq 10 ]]; then
    return 0
  elif [[ "$check_rc" -ne 0 ]]; then
    return 1
  fi

  ensure_venv
  mkdir -p "$DATA_DIR"

  printf '%s\n' "$$" > "$PID_FILE"
  echo "Iniciando ZeroXCryp en primer plano en http://${HEALTH_HOST}:${APP_PORT} (bind ${APP_HOST}:${APP_PORT})..."
  exec "$VENV_PY" -m uvicorn api.main:app --host "$APP_HOST" --port "$APP_PORT"
}

do_status() {
  load_app_config
  local pid=""
  local pid_alive=0

  if [[ -f "$PID_FILE" ]]; then
    pid="$(read_pid_file)"
    if [[ -n "$pid" ]] && is_zeroxcryp_pid "$pid"; then
      pid_alive=1
    fi
  fi

  local port_busy=0
  if is_port_busy "$HEALTH_HOST" "$APP_PORT"; then
    port_busy=1
  fi

  if [[ "$pid_alive" -eq 0 && "$port_busy" -eq 0 ]]; then
    echo "ZeroXCryp no esta en ejecucion."
    return 1
  fi

  local code body
  code="$(http_health_code)"
  code="${code//$'\r'/}"
  body="$(http_health_body)"

  if [[ "$pid_alive" -eq 1 ]]; then
    echo "ZeroXCryp activo (PID ${pid}) en http://${HEALTH_HOST}:${APP_PORT}"
  else
    echo "Puerto ${APP_PORT} ocupado (sin PID valido en ${PID_FILE}) en http://${HEALTH_HOST}:${APP_PORT}"
  fi
  echo "/api/health -> HTTP ${code}${body:+ ${body}}"

  if [[ "$code" == "200" ]]; then
    return 0
  fi
  if [[ "$code" == "503" ]]; then
    echo "La API esta activa, pero no puede conectar a MySQL. Verifica MySQL y las variables MYSQL_* en .env." >&2
  fi
  return 1
}

do_logs() {
  if [[ ! -f "$LOG_FILE" ]]; then
    echo "Todavia no existe ${LOG_FILE}. Inicia primero con: ./start-linux.sh start" >&2
    exit 1
  fi
  exec tail -n 60 -f "$LOG_FILE"
}

mode="start"
declare -a extra_args=()
mode_set=0

for arg in "$@"; do
  case "$arg" in
    --no-browser)
      NO_BROWSER=1
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      if [[ "$mode_set" -eq 0 ]]; then
        mode="$arg"
        mode_set=1
      else
        extra_args+=("$arg")
      fi
      ;;
  esac
done

case "$mode" in
  start)
    if [[ "${#extra_args[@]}" -gt 0 ]]; then
      usage >&2
      exit 2
    fi
    do_start
    ;;
  run)
    if [[ "${#extra_args[@]}" -gt 0 ]]; then
      usage >&2
      exit 2
    fi
    do_run
    ;;
  stop)
    if [[ "${#extra_args[@]}" -gt 0 ]]; then
      usage >&2
      exit 2
    fi
    do_stop
    ;;
  restart)
    if [[ "${#extra_args[@]}" -gt 0 ]]; then
      usage >&2
      exit 2
    fi
    do_stop || true
    do_start
    ;;
  status)
    if [[ "${#extra_args[@]}" -gt 0 ]]; then
      usage >&2
      exit 2
    fi
    do_status
    ;;
  logs)
    if [[ "${#extra_args[@]}" -gt 0 ]]; then
      usage >&2
      exit 2
    fi
    do_logs
    ;;
  admin)
    ensure_env
    ensure_venv
    exec "$VENV_PY" scripts/admin_cli.py "${extra_args[@]}"
    ;;
  schema)
    ensure_env
    ensure_venv
    exec "$VENV_PY" scripts/admin_cli.py --apply-schema "${extra_args[@]}"
    ;;
  *)
    usage >&2
    exit 2
    ;;
esac
