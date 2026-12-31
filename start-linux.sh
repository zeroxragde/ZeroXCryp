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
MYSQL_HOST="127.0.0.1"
MYSQL_PORT="3306"
MYSQL_DATABASE="zeroxcryp"

NO_BROWSER=0
BACKGROUND=0
MENU_MODE=0
MENU_STARTED_SERVER=0
MENU_CLEANED_UP=0
CR=$'\r'

STATE_CODE="stopped"
STATE_PID=""
STATE_HTTP_CODE="000"
STATE_TEXT="Detenido"
STATE_HAS_ZEROXCRYP=0

usage() {
  cat <<'EOF'
Uso: ./start-linux.sh [comando] [opciones]

Sin argumentos abre el menu interactivo (paridad con start-windows.bat),
salvo que ZEROXCRYP_NONINTERACTIVE=1 (en ese caso ejecuta start).

Comandos:
  start      Inicia ZeroXCryp visible en primer plano (sin nohup salvo --background)
  run        Inicia ZeroXCryp en primer plano (ideal para servidor o systemd)
  stop       Detiene el proceso y sus hijos limpiamente y borra data/zeroxcryp.pid
  restart    Ejecuta stop seguido de start
  status     Muestra si esta activo, el PID, bind, MySQL y /api/health
  logs       Muestra tail -n 60 -f data/zeroxcryp.log
  admin      Ejecuta .venv/bin/python scripts/admin_cli.py
  schema     Ejecuta .venv/bin/python scripts/admin_cli.py --apply-schema

Opciones:
  --background, --detach  Ejecuta en segundo plano con nohup (solo si se pide explicitamente)
  --no-browser            No intenta abrir el navegador con xdg-open al iniciar
  -h, --help              Muestra esta ayuda
EOF
}

require_python3() {
  if ! command -v python3 >/dev/null 2>&1; then
    echo "No encontre python3. En Debian/Ubuntu instala con:" >&2
    echo "  sudo apt update && sudo apt install -y python3 python3-venv python3-pip" >&2
    return 1
  fi
  if ! python3 -c 'import sys; raise SystemExit(0 if sys.version_info >= (3, 10) else 1)' >/dev/null 2>&1; then
    local py_ver
    py_ver="$(python3 -c 'import sys; print(".".join(map(str, sys.version_info[:3])))' 2>/dev/null || echo "desconocida")"
    echo "Se requiere Python 3.10 o superior (encontrado: ${py_ver})." >&2
    return 1
  fi
  return 0
}

print_venv_apt_hint() {
  echo "Falta el soporte de venv o pip para Python 3. En Debian/Ubuntu instala con:" >&2
  echo "  sudo apt update && sudo apt install -y python3-venv python3-pip" >&2
}

ensure_env() {
  require_python3 || return 1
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
    "# Bind del servidor FastAPI/uvicorn:",
    "# - 127.0.0.1: solo local / reverse proxy nativo en el mismo host (Nginx, Caddy, systemd)",
    "# - 0.0.0.0: todas las interfaces / reverse proxy en Docker o host externo (evita 502 por conexion rechazada)",
    "APP_HOST=127.0.0.1",
    "APP_PORT=8000",
    "",
]
env_path.write_text("\n".join(lines), encoding="utf-8")
PY
    echo "Cree ${ENV_FILE} con JWT_SECRET, VAULT_MASTER_KEY y APP_API_TOKEN aleatorios."
    echo "Configura MYSQL_HOST, MYSQL_USER y MYSQL_PASSWORD en ${ENV_FILE} y vuelve a iniciar." >&2
    return 1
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
  MYSQL_HOST="127.0.0.1"
  MYSQL_PORT="3306"
  MYSQL_DATABASE="zeroxcryp"
  if [[ -f "$ENV_FILE" ]] && command -v python3 >/dev/null 2>&1; then
    local -a cfg_lines=()
    local line
    while IFS= read -r line; do
      cfg_lines+=("${line//"$CR"/}")
    done < <(
      python3 - "$ENV_FILE" <<'PY' | tr -d '\r'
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

def get(name: str, default: str) -> str:
    return (values.get(name) or default).strip() or default

print(get("APP_HOST", "127.0.0.1"))
print(get("APP_PORT", "8000"))
print(get("MYSQL_HOST", "127.0.0.1"))
print(get("MYSQL_PORT", "3306"))
print(get("MYSQL_DATABASE", "zeroxcryp"))
PY
    ) || true
    if [[ "${#cfg_lines[@]}" -ge 5 ]]; then
      APP_HOST="${cfg_lines[0]}"
      APP_PORT="${cfg_lines[1]}"
      MYSQL_HOST="${cfg_lines[2]}"
      MYSQL_PORT="${cfg_lines[3]}"
      MYSQL_DATABASE="${cfg_lines[4]}"
    fi
  fi

  if ! [[ "$APP_PORT" =~ ^[0-9]+$ ]] || (( APP_PORT < 1 || APP_PORT > 65535 )); then
    echo "APP_PORT invalido en ${ENV_FILE}. Debe ser un numero entre 1 y 65535." >&2
    return 1
  fi

  HEALTH_HOST="$APP_HOST"
  if [[ "$HEALTH_HOST" == "0.0.0.0" || "$HEALTH_HOST" == "::" || "$HEALTH_HOST" == "[::]" ]]; then
    HEALTH_HOST="127.0.0.1"
  fi
  return 0
}

bind_mode_label() {
  case "$APP_HOST" in
    127.0.0.1|localhost|::1|"[::1]")
      printf '%s' "solo local"
      ;;
    0.0.0.0|::|"[::]")
      printf '%s' "todas las interfaces / proxy externo"
      ;;
    *)
      printf '%s' "interfaz especifica"
      ;;
  esac
}

ensure_venv() {
  require_python3 || return 1

  local need_create=0
  if [[ ! -x "$VENV_PY" ]]; then
    need_create=1
  elif ! "$VENV_PY" -c 'import sys; raise SystemExit(0 if sys.version_info >= (3, 10) else 1)' >/dev/null 2>&1; then
    need_create=1
  fi

  if [[ "$need_create" -eq 1 ]]; then
    if ! python3 -c 'import venv, ensurepip' >/dev/null 2>&1; then
      print_venv_apt_hint
      return 1
    fi
    echo "Creando entorno virtual ${VENV_DIR}..."
    if ! python3 -m venv "$VENV_DIR"; then
      print_venv_apt_hint
      return 1
    fi
  fi

  if ! "$VENV_PY" -m pip --version >/dev/null 2>&1; then
    print_venv_apt_hint
    echo "Si ya existe una carpeta ${VENV_DIR} incompleta, eliminala (rm -rf ${VENV_DIR}) y reintenta." >&2
    return 1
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
  current_hash="${current_hash//"$CR"/}"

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
    "$VENV_PY" -m pip install -r "$REQ_FILE" || return 1
    printf '%s\n' "$current_hash" > "$REQ_STAMP"
  fi
  return 0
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
  command -v python3 >/dev/null 2>&1 || return 0
  python3 - "$script_dir" "$$" <<'PY'
import os
import sys
from pathlib import Path

repo_dir = os.path.realpath(sys.argv[1])
self_pid = int(sys.argv[2])
proc = Path("/proc")
if not proc.is_dir():
    raise SystemExit(0)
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
proc = Path("/proc")
if not proc.is_dir():
    raise SystemExit(0)
for entry in proc.iterdir():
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

has_gui_browser() {
  [[ -n "${DISPLAY:-}" || -n "${WAYLAND_DISPLAY:-}" ]] && command -v xdg-open >/dev/null 2>&1
}

open_browser() {
  local url="$1"
  if [[ "$NO_BROWSER" -eq 1 ]]; then
    return 0
  fi
  if has_gui_browser; then
    xdg-open "$url" >/dev/null 2>&1 &
    return 0
  fi
  return 1
}

get_server_state() {
  STATE_CODE="stopped"
  STATE_PID=""
  STATE_HTTP_CODE="000"
  STATE_TEXT="Detenido"
  STATE_HAS_ZEROXCRYP=0

  local pid=""
  if [[ -f "$PID_FILE" ]]; then
    pid="$(read_pid_file)"
    if [[ -n "$pid" ]] && is_zeroxcryp_pid "$pid"; then
      STATE_PID="$pid"
      STATE_HAS_ZEROXCRYP=1
    fi
  fi

  if [[ "$STATE_HAS_ZEROXCRYP" -eq 0 ]]; then
    local orphan_pid
    orphan_pid="$(find_orphan_pids | head -n 1 || true)"
    if [[ -n "$orphan_pid" ]] && is_zeroxcryp_pid "$orphan_pid"; then
      STATE_PID="$orphan_pid"
      STATE_HAS_ZEROXCRYP=1
    fi
  fi

  local port_busy=0
  if is_port_busy "$HEALTH_HOST" "$APP_PORT"; then
    port_busy=1
  fi

  if [[ "$STATE_HAS_ZEROXCRYP" -eq 1 ]]; then
    STATE_HTTP_CODE="$(http_health_code)"
    STATE_HTTP_CODE="${STATE_HTTP_CODE//"$CR"/}"
    if [[ "$STATE_HTTP_CODE" == "200" ]]; then
      STATE_CODE="running"
      STATE_TEXT="ACTIVO (PID ${STATE_PID})"
    else
      STATE_CODE="alive_unhealthy"
      STATE_TEXT="Proceso activo sin respuesta /api/health (PID ${STATE_PID}, HTTP ${STATE_HTTP_CODE})"
    fi
    return 0
  fi

  if [[ "$port_busy" -eq 1 ]]; then
    STATE_HTTP_CODE="$(http_health_code)"
    STATE_HTTP_CODE="${STATE_HTTP_CODE//"$CR"/}"
    if [[ "$STATE_HTTP_CODE" == "200" ]]; then
      STATE_CODE="running"
      STATE_TEXT="ACTIVO en puerto ${APP_PORT} (sin PID en ${PID_FILE})"
    else
      STATE_CODE="port_busy"
      STATE_TEXT="Puerto ${APP_PORT} ocupado sin respuesta /api/health (HTTP ${STATE_HTTP_CODE})"
    fi
    return 0
  fi

  STATE_CODE="stopped"
  STATE_TEXT="DETENIDO"
  return 0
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
  load_app_config || return 1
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
  return 0
}

check_single_instance_before_start() {
  local pid=""
  if [[ -f "$PID_FILE" ]]; then
    pid="$(read_pid_file)"
    if [[ -n "$pid" ]] && is_zeroxcryp_pid "$pid"; then
      local code
      code="$(http_health_code)"
      code="${code//"$CR"/}"
      if [[ "$code" == "200" ]]; then
        echo "ZeroXCryp ya esta en ejecucion (PID ${pid}) en http://${HEALTH_HOST}:${APP_PORT}"
        open_browser "http://${HEALTH_HOST}:${APP_PORT}" || true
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

_fg_stop_pid() {
  local fg_pid=""
  fg_pid="$(read_pid_file || true)"
  if [[ -n "$fg_pid" ]] && is_zeroxcryp_pid "$fg_pid"; then
    kill -TERM "$fg_pid" 2>/dev/null || true
  fi
}

do_start_foreground() {
  ensure_env || return 1
  load_app_config || return 1

  local check_rc=0
  check_single_instance_before_start || check_rc=$?
  if [[ "$check_rc" -eq 10 ]]; then
    return 0
  elif [[ "$check_rc" -ne 0 ]]; then
    return 1
  fi

  ensure_venv || return 1
  mkdir -p "$DATA_DIR"

  local bind_label
  bind_label="$(bind_mode_label)"
  echo "Iniciando ZeroXCryp en primer plano (${APP_HOST}:${APP_PORT}). Pulsa Ctrl+C para detener y volver."
  echo "URL  : http://${HEALTH_HOST}:${APP_PORT} (${bind_label})"
  echo "MySQL: ${MYSQL_HOST}:${MYSQL_PORT}/${MYSQL_DATABASE}"
  echo "------------------------------------------------------------"

  local fg_rc=0
  local fg_interrupted=0
  local fg_exit_code=0
  local prev_int_trap prev_term_trap prev_hup_trap
  prev_int_trap="$(trap -p INT || true)"
  prev_term_trap="$(trap -p TERM || true)"
  prev_hup_trap="$(trap -p HUP || true)"

  trap 'fg_interrupted=1' INT
  trap 'fg_interrupted=1; fg_exit_code=143; _fg_stop_pid' TERM
  trap 'fg_interrupted=1; fg_exit_code=129; _fg_stop_pid' HUP

  MENU_STARTED_SERVER=1
  (
    trap - INT TERM HUP
    printf '%s\n' "${BASHPID:-$$}" > "$PID_FILE"
    exec env -u ZEROXCRYP_PARENT_PID "$VENV_PY" -m uvicorn api.main:app --host "$APP_HOST" --port "$APP_PORT"
  ) || fg_rc=$?

  local leftover_pid=""
  leftover_pid="$(read_pid_file || true)"
  if [[ -n "$leftover_pid" ]] && is_zeroxcryp_pid "$leftover_pid"; then
    stop_pid_tree "$leftover_pid"
  fi
  rm -f "$PID_FILE"
  MENU_STARTED_SERVER=0

  if [[ -n "$prev_int_trap" ]]; then eval "$prev_int_trap"; else trap - INT; fi
  if [[ -n "$prev_term_trap" ]]; then eval "$prev_term_trap"; else trap - TERM; fi
  if [[ -n "$prev_hup_trap" ]]; then eval "$prev_hup_trap"; else trap - HUP; fi

  if (( fg_exit_code != 0 )); then
    exit "$fg_exit_code"
  fi

  echo
  echo "------------------------------------------------------------"
  if [[ "$MENU_MODE" -eq 1 ]]; then
    if [[ "$fg_interrupted" -eq 1 || "$fg_rc" -eq 0 || "$fg_rc" -eq 130 ]]; then
      echo "Servidor detenido. Volviendo al menu..."
    else
      echo "El servidor finalizo con codigo ${fg_rc}. Volviendo al menu..." >&2
    fi
    return 0
  fi

  if [[ "$fg_interrupted" -eq 1 || "$fg_rc" -eq 0 || "$fg_rc" -eq 130 ]]; then
    echo "ZeroXCryp detenido limpiamente."
    return 0
  fi
  return "$fg_rc"
}

do_start_background() {
  ensure_env || return 1
  load_app_config || return 1

  local check_rc=0
  check_single_instance_before_start || check_rc=$?
  if [[ "$check_rc" -eq 10 ]]; then
    return 0
  elif [[ "$check_rc" -ne 0 ]]; then
    return 1
  fi

  ensure_venv || return 1
  mkdir -p "$DATA_DIR"

  local app_pid=""
  local bind_label
  bind_label="$(bind_mode_label)"

  echo "Iniciando ZeroXCryp en segundo plano (--background, bind ${APP_HOST}:${APP_PORT} [${bind_label}])..."
  nohup env -u ZEROXCRYP_PARENT_PID "$VENV_PY" -m uvicorn api.main:app --host "$APP_HOST" --port "$APP_PORT" >> "$LOG_FILE" 2>&1 < /dev/null &
  app_pid=$!
  disown "$app_pid" 2>/dev/null || true
  printf '%s\n' "$app_pid" > "$PID_FILE"

  echo "Esperando a /api/health en http://${HEALTH_HOST}:${APP_PORT}/api/health ..."
  local last_code="000"
  local attempt
  for attempt in $(seq 1 15); do
    last_code="$(http_health_code)"
    last_code="${last_code//"$CR"/}"
    if [[ "$last_code" == "200" ]]; then
      echo "ZeroXCryp esta disponible en http://${HEALTH_HOST}:${APP_PORT} (PID ${app_pid})."
      echo "Bind: ${APP_HOST}:${APP_PORT} (${bind_label})."
      if [[ "$NO_BROWSER" -eq 0 ]]; then
        if has_gui_browser; then
          open_browser "http://${HEALTH_HOST}:${APP_PORT}" || true
        fi
      fi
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
    echo "La API arranco en http://${HEALTH_HOST}:${APP_PORT} (PID ${app_pid}), pero no pudo conectar a MySQL (${MYSQL_HOST}:${MYSQL_PORT}/${MYSQL_DATABASE})." >&2
    echo "Verifica que el servicio MySQL este activo, aplica el esquema con './start-linux.sh schema' (u opcion 8) y revisa MYSQL_* en .env." >&2
  else
    echo "La API no respondio HTTP 200 en /api/health (ultimo codigo: ${last_code}). Revisa los logs con: ./start-linux.sh logs (u opcion 5)." >&2
  fi
  return 1
}

do_start() {
  if [[ "$BACKGROUND" -eq 1 ]]; then
    do_start_background
  else
    do_start_foreground
  fi
}

do_run() {
  do_start_foreground
}

do_status() {
  load_app_config || return 1
  get_server_state

  local bind_label
  bind_label="$(bind_mode_label)"

  echo "URL   : http://${HEALTH_HOST}:${APP_PORT}"
  echo "Bind  : ${APP_HOST}:${APP_PORT} (${bind_label})"
  echo "MySQL : ${MYSQL_HOST}:${MYSQL_PORT}/${MYSQL_DATABASE}"

  if [[ "$STATE_CODE" == "stopped" ]]; then
    echo "Estado: DETENIDO"
    return 1
  fi

  local body
  body="$(http_health_body)"
  echo "Estado: ${STATE_TEXT}"
  echo "/api/health -> HTTP ${STATE_HTTP_CODE}${body:+ ${body}}"

  if [[ "$STATE_HTTP_CODE" == "200" ]]; then
    return 0
  fi
  if [[ "$STATE_HTTP_CODE" == "503" ]]; then
    echo "La API esta activa, pero no puede conectar a MySQL. Verifica MySQL y las variables MYSQL_* en .env." >&2
  fi
  return 1
}

do_logs() {
  if [[ ! -f "$LOG_FILE" ]]; then
    echo "Todavia no existe ${LOG_FILE}. Inicia primero con: ./start-linux.sh start" >&2
    return 1
  fi
  exec tail -n 60 -f "$LOG_FILE"
}

do_logs_menu() {
  if [[ ! -f "$LOG_FILE" ]]; then
    echo "Todavia no existe ${LOG_FILE}. Inicia primero con la opcion 1."
    return 0
  fi
  echo "Mostrando logs en vivo de ${LOG_FILE} (pulsa Ctrl+C para volver al menu)..."
  echo "------------------------------------------------------------"
  local prev_int_trap
  prev_int_trap="$(trap -p INT || true)"
  trap ':' INT
  (
    trap - INT
    exec tail -n 60 -f "$LOG_FILE"
  ) || true
  if [[ -n "$prev_int_trap" ]]; then
    eval "$prev_int_trap"
  else
    trap - INT
  fi
  echo
  echo "------------------------------------------------------------"
  echo "Volviendo al menu..."
  return 0
}

menu_pause() {
  if [[ "${ZEROXCRYP_NONINTERACTIVE:-0}" == "1" || ! -t 0 ]]; then
    return 0
  fi
  read -r -p "Presiona Enter para continuar... " _ || true
}

should_stop_on_menu_exit() {
  if [[ "$MENU_STARTED_SERVER" -eq 1 ]]; then
    return 0
  fi
  local pid=""
  if [[ -f "$PID_FILE" ]]; then
    pid="$(read_pid_file)"
    if [[ -n "$pid" ]] && is_zeroxcryp_pid "$pid"; then
      return 0
    fi
  fi
  local orphan_pid
  orphan_pid="$(find_orphan_pids | head -n 1 || true)"
  if [[ -n "$orphan_pid" ]] && is_zeroxcryp_pid "$orphan_pid"; then
    return 0
  fi
  return 1
}

menu_cleanup() {
  if [[ "${MENU_CLEANED_UP:-0}" -eq 1 ]]; then
    return 0
  fi
  MENU_CLEANED_UP=1
  if should_stop_on_menu_exit; then
    echo
    echo "Deteniendo servidor ZeroXCryp antes de salir..."
    do_stop || true
  fi
}

run_menu() {
  MENU_MODE=1
  MENU_STARTED_SERVER=0
  MENU_CLEANED_UP=0
  local empty_inputs=0

  trap 'menu_cleanup' EXIT
  trap 'menu_cleanup; exit 129' HUP
  trap 'menu_cleanup; exit 143' TERM
  trap 'echo; echo "Usa la opcion 0 para salir limpiamente."' INT

  while true; do
    if [[ -t 1 ]]; then
      clear 2>/dev/null || true
    fi
    load_app_config || true
    get_server_state
    local bind_label
    bind_label="$(bind_mode_label)"

    echo "============================================================"
    echo "  ZeroXCryp - Panel de Control Linux"
    echo "============================================================"
    echo "  Estado : ${STATE_TEXT}"
    echo "  URL    : http://${HEALTH_HOST}:${APP_PORT}"
    echo "  Bind   : ${APP_HOST}:${APP_PORT} (${bind_label})"
    echo "  MySQL  : ${MYSQL_HOST}:${MYSQL_PORT}/${MYSQL_DATABASE}"
    echo "============================================================"
    echo "  1. Iniciar servidor en primer plano (logs en vivo, Ctrl+C para volver)"
    echo "  2. Detener servidor"
    echo "  3. Reiniciar servidor"
    echo "  4. Estado del servidor y prueba de conexion MySQL"
    echo "  5. Ver logs en vivo"
    echo "  6. Abrir la web en el navegador"
    echo "  7. Gestion y recuperacion de usuarios"
    echo "  8. Aplicar/verificar esquema MySQL (database/schema.sql)"
    echo "  0. Salir"
    echo

    local menu_choice=""
    if ! IFS= read -r -p "Selecciona una opcion [0-8]: " menu_choice; then
      echo
      exit 0
    fi
    menu_choice="${menu_choice%"$CR"}"
    menu_choice="${menu_choice//[[:space:]]/}"

    if [[ -z "$menu_choice" ]]; then
      empty_inputs=$((empty_inputs + 1))
      if (( empty_inputs >= 3 )); then
        exit 0
      fi
      continue
    fi
    empty_inputs=0

    case "$menu_choice" in
      1)
        echo
        do_start_foreground || true
        echo
        menu_pause
        ;;
      2)
        echo
        do_stop || true
        MENU_STARTED_SERVER=0
        echo
        menu_pause
        ;;
      3)
        echo
        do_stop || true
        MENU_STARTED_SERVER=0
        do_start_foreground || true
        echo
        menu_pause
        ;;
      4)
        echo
        do_status || true
        echo
        if ensure_env && ensure_venv; then
          "$VENV_PY" scripts/admin_cli.py --check-db || true
        fi
        echo
        menu_pause
        ;;
      5)
        echo
        do_logs_menu || true
        echo
        menu_pause
        ;;
      6)
        echo
        load_app_config || true
        get_server_state
        if [[ "$STATE_CODE" != "running" ]]; then
          echo "El servidor no esta respondiendo en http://${HEALTH_HOST}:${APP_PORT}."
          echo "Inicia primero con la opcion 1."
        elif has_gui_browser; then
          echo "Abriendo http://${HEALTH_HOST}:${APP_PORT} ..."
          open_browser "http://${HEALTH_HOST}:${APP_PORT}" || true
        else
          echo "Entorno sin interfaz grafica (SSH/headless) o xdg-open no disponible."
          echo "Abre manualmente en tu navegador: http://${HEALTH_HOST}:${APP_PORT}"
          if [[ "$APP_HOST" == "0.0.0.0" || "$APP_HOST" == "::" || "$APP_HOST" == "[::]" ]]; then
            echo "(Tambien accesible en la IP/dominio del servidor por el puerto ${APP_PORT})"
          fi
        fi
        echo
        menu_pause
        ;;
      7)
        echo
        if ensure_env && ensure_venv; then
          "$VENV_PY" scripts/admin_cli.py || true
        fi
        echo
        menu_pause
        ;;
      8)
        echo
        if ensure_env && ensure_venv; then
          "$VENV_PY" scripts/admin_cli.py --apply-schema || true
        fi
        echo
        menu_pause
        ;;
      0)
        exit 0
        ;;
      *)
        echo "Opcion no valida."
        menu_pause
        ;;
    esac
  done
}

mode=""
declare -a extra_args=()
mode_set=0

for arg in "$@"; do
  case "$arg" in
    --no-browser)
      NO_BROWSER=1
      ;;
    --background|--detach)
      BACKGROUND=1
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

if [[ -z "$mode" ]]; then
  if [[ "${ZEROXCRYP_NONINTERACTIVE:-0}" == "1" || "$NO_BROWSER" -eq 1 || "$BACKGROUND" -eq 1 ]]; then
    mode="start"
  else
    run_menu
    exit 0
  fi
fi

case "$mode" in
  start)
    if [[ "${#extra_args[@]}" -gt 0 ]]; then
      usage >&2
      exit 2
    fi
    do_start
    ;;
  run)
    if [[ "${#extra_args[@]}" -gt 0 || "$BACKGROUND" -eq 1 ]]; then
      usage >&2
      exit 2
    fi
    do_run
    ;;
  stop)
    if [[ "${#extra_args[@]}" -gt 0 || "$BACKGROUND" -eq 1 ]]; then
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
    if [[ "${#extra_args[@]}" -gt 0 || "$BACKGROUND" -eq 1 ]]; then
      usage >&2
      exit 2
    fi
    do_status
    ;;
  logs)
    if [[ "${#extra_args[@]}" -gt 0 || "$BACKGROUND" -eq 1 ]]; then
      usage >&2
      exit 2
    fi
    do_logs
    ;;
  admin)
    if [[ "$BACKGROUND" -eq 1 ]]; then
      usage >&2
      exit 2
    fi
    ensure_env || exit 1
    ensure_venv || exit 1
    exec "$VENV_PY" scripts/admin_cli.py "${extra_args[@]}"
    ;;
  schema)
    if [[ "$BACKGROUND" -eq 1 ]]; then
      usage >&2
      exit 2
    fi
    ensure_env || exit 1
    ensure_venv || exit 1
    exec "$VENV_PY" scripts/admin_cli.py --apply-schema "${extra_args[@]}"
    ;;
  *)
    usage >&2
    exit 2
    ;;
esac
