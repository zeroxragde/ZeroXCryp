import base64
import ctypes
import hashlib
import hmac
import os
import secrets
import smtplib
import ssl
import sys
import threading
from contextlib import asynccontextmanager
from datetime import datetime, timedelta, timezone
from email.message import EmailMessage
from pathlib import Path
from typing import Literal
from uuid import UUID

import mysql.connector
from argon2 import PasswordHasher
from argon2.exceptions import InvalidHashError, VerificationError, VerifyMismatchError
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from fastapi import Depends, FastAPI, Header, HTTPException, Request, status
from fastapi.responses import FileResponse, JSONResponse
from jose import JWTError, jwt
from pydantic import BaseModel, EmailStr, Field

ROOT = Path(__file__).resolve().parents[1]
WEB = ROOT / "web"
DOWNLOADS_APK_PATH = ROOT / "downloads" / "ZeroXCryp.apk"
ANDROID_APK_PATH = ROOT / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
LOCK_FILE = ROOT / "data" / "zeroxcryp.lock"
PID_FILE = ROOT / "data" / "zeroxcryp.pid"


def _load_dotenv(path: Path) -> None:
    if not path.is_file():
        return
    for raw_line in path.read_text(encoding="utf-8", errors="ignore").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        key = key.strip()
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in ("'", '"'):
            value = value[1:-1]
        if key:
            os.environ.setdefault(key, value)


_load_dotenv(ROOT / ".env")

JWT_SECRET = os.environ.get("JWT_SECRET", "")
VAULT_MASTER_KEY = os.environ.get("VAULT_MASTER_KEY", "")
APP_API_TOKEN = os.environ.get("APP_API_TOKEN", "")
JWT_ALGORITHM = "HS256"
MIN_SESSION_DAYS = 1
MAX_SESSION_DAYS = 90
MAX_FAILED_LOGINS = 5
MAX_RESET_CODE_ATTEMPTS = 5
RESET_CODE_TTL_MINUTES = 15
LOCKED_ACCOUNT_MESSAGE = "Cuenta bloqueada por 5 intentos fallidos. Recupera tu contraseña con tu correo electrónico."
password_hasher = PasswordHasher(time_cost=3, memory_cost=65536, parallelism=2)


def _ensure_schema_extensions() -> None:
    """Idempotently ensure session_days column and api_tokens table exist."""
    connection = None
    cursor = None
    try:
        db_name = os.environ.get("MYSQL_DATABASE", "zeroxcryp")
        connection = mysql.connector.connect(
            host=os.environ.get("MYSQL_HOST", "127.0.0.1"),
            port=int(os.environ.get("MYSQL_PORT", "3306")),
            user=os.environ.get("MYSQL_USER", "zeroxcryp_app"),
            password=os.environ.get("MYSQL_PASSWORD", ""),
            database=db_name,
            autocommit=False,
            connection_timeout=5,
            client_flags=[mysql.connector.ClientFlag.FOUND_ROWS],
        )
        cursor = connection.cursor()
        cursor.execute(
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
            "WHERE TABLE_SCHEMA = %s AND TABLE_NAME = 'users' AND COLUMN_NAME = 'session_days'",
            (db_name,),
        )
        if cursor.fetchone()[0] == 0:
            cursor.execute(
                "ALTER TABLE users ADD COLUMN session_days INT NOT NULL DEFAULT 1 AFTER vault_check_nonce"
            )
        cursor.execute(
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
            "WHERE TABLE_SCHEMA = %s AND TABLE_NAME = 'users' AND COLUMN_NAME = 'session_days_configured'",
            (db_name,),
        )
        if cursor.fetchone()[0] == 0:
            cursor.execute(
                "ALTER TABLE users ADD COLUMN session_days_configured TINYINT(1) NOT NULL DEFAULT 0 AFTER session_days"
            )
        user_security_columns = [
            ("failed_login_attempts", "INT NOT NULL DEFAULT 0 AFTER session_days_configured"),
            ("locked_at", "DATETIME NULL AFTER failed_login_attempts"),
            ("reset_code_hash", "VARCHAR(128) NULL AFTER locked_at"),
            ("reset_code_expires_at", "DATETIME NULL AFTER reset_code_hash"),
            ("reset_code_attempts", "INT NOT NULL DEFAULT 0 AFTER reset_code_expires_at"),
        ]
        for col_name, col_def in user_security_columns:
            cursor.execute(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
                "WHERE TABLE_SCHEMA = %s AND TABLE_NAME = 'users' AND COLUMN_NAME = %s",
                (db_name, col_name),
            )
            if cursor.fetchone()[0] == 0:
                cursor.execute(f"ALTER TABLE users ADD COLUMN {col_name} {col_def}")
        cursor.execute(
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
            "WHERE TABLE_SCHEMA = %s AND TABLE_NAME = 'users' AND COLUMN_NAME = 'vault_key_wrapped'",
            (db_name,),
        )
        if cursor.fetchone()[0] == 0:
            cursor.execute(
                "ALTER TABLE users ADD COLUMN vault_key_wrapped TEXT NULL AFTER vault_check_nonce"
            )
        cursor.execute(
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
            "WHERE TABLE_SCHEMA = %s AND TABLE_NAME = 'users' AND COLUMN_NAME = 'vault_key_wrap_nonce'",
            (db_name,),
        )
        if cursor.fetchone()[0] == 0:
            cursor.execute(
                "ALTER TABLE users ADD COLUMN vault_key_wrap_nonce VARCHAR(64) NULL AFTER vault_key_wrapped"
            )
        cursor.execute(
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
            "WHERE TABLE_SCHEMA = %s AND TABLE_NAME = 'vault_items' AND COLUMN_NAME = 'sort_order'",
            (db_name,),
        )
        if cursor.fetchone()[0] == 0:
            cursor.execute(
                "ALTER TABLE vault_items ADD COLUMN sort_order INT NOT NULL DEFAULT 0 AFTER card_color"
            )
        cursor.execute(
            """
            CREATE TABLE IF NOT EXISTS api_tokens (
              id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
              user_id BIGINT UNSIGNED NOT NULL,
              label VARCHAR(80) NOT NULL,
              token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
              created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
              expires_at TIMESTAMP(3) NOT NULL,
              last_used_at TIMESTAMP(3) NULL DEFAULT NULL,
              revoked_at TIMESTAMP(3) NULL DEFAULT NULL,
              PRIMARY KEY (id),
              UNIQUE KEY uq_api_tokens_hash (token_hash),
              KEY ix_api_tokens_user_active (user_id, revoked_at, expires_at),
              CONSTRAINT fk_api_tokens_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
            ) ENGINE=InnoDB
            """
        )
        connection.commit()
    except (mysql.connector.Error, ValueError):
        if connection is not None:
            connection.rollback()
    finally:
        if cursor is not None:
            cursor.close()
        if connection is not None:
            connection.close()


def _should_acquire_process_lock() -> bool:
    override = os.environ.get("ZEROXCRYP_PROCESS_LOCK", "").strip().lower()
    if override in {"0", "false", "no", "off"}:
        return False
    if override in {"1", "true", "yes", "on"}:
        return True
    if os.environ.get("PYTEST_CURRENT_TEST") or "pytest" in sys.modules:
        return False
    return True


def _acquire_process_lock(lock_path: Path = LOCK_FILE) -> int:
    """Acquire a non-blocking exclusive process lock on lock_path."""
    lock_path.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(str(lock_path), os.O_CREAT | os.O_RDWR, 0o600)
    try:
        if os.name == "nt":
            import msvcrt

            os.lseek(fd, 0, os.SEEK_SET)
            msvcrt.locking(fd, msvcrt.LK_NBLCK, 1)
        else:
            import fcntl

            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError as exc:
        os.close(fd)
        raise RuntimeError(
            f"Ya existe otra instancia activa de ZeroXCryp (candado ocupado: {lock_path})."
        ) from exc

    os.lseek(fd, 0, os.SEEK_SET)
    os.ftruncate(fd, 0)
    os.write(fd, f"{os.getpid()}\n".encode("ascii"))
    return fd


def _release_process_lock(fd: int | None) -> None:
    """Release and close the process lock file descriptor."""
    if fd is None:
        return
    try:
        if os.name == "nt":
            import msvcrt

            os.lseek(fd, 0, os.SEEK_SET)
            msvcrt.locking(fd, msvcrt.LK_UNLCK, 1)
        else:
            import fcntl

            fcntl.flock(fd, fcntl.LOCK_UN)
    except OSError:
        pass
    finally:
        try:
            os.close(fd)
        except OSError:
            pass


def _cleanup_pid_file() -> None:
    """Remove PID_FILE if it belongs to the current process."""
    try:
        if PID_FILE.is_file() and PID_FILE.read_text(encoding="ascii", errors="ignore").strip() == str(os.getpid()):
            PID_FILE.unlink(missing_ok=True)
    except OSError:
        pass


def _is_parent_alive(parent_pid: int) -> bool:
    """Check whether the given parent process ID is still running."""
    if parent_pid <= 0:
        return False
    if os.name == "nt":
        kernel32 = ctypes.windll.kernel32
        PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
        STILL_ACTIVE = 259
        handle = kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, parent_pid)
        if not handle:
            return False
        try:
            exit_code = ctypes.c_ulong(0)
            if not kernel32.GetExitCodeProcess(handle, ctypes.byref(exit_code)):
                return False
            return exit_code.value == STILL_ACTIVE
        finally:
            kernel32.CloseHandle(handle)
    try:
        os.kill(parent_pid, 0)
        return True
    except OSError:
        return False


def _start_parent_watchdog(
    parent_pid: int, lock_fd_ref: list[int | None], stop_event: threading.Event
) -> threading.Thread:
    """Watch the launcher parent process and terminate the server if the parent exits."""

    def _watch() -> None:
        if os.name == "nt":
            kernel32 = ctypes.windll.kernel32
            SYNCHRONIZE = 0x00100000
            PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
            WAIT_OBJECT_0 = 0
            handle = kernel32.OpenProcess(SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION, False, parent_pid)
            if handle:
                try:
                    while not stop_event.is_set():
                        wait_res = kernel32.WaitForSingleObject(handle, 500)
                        if wait_res == WAIT_OBJECT_0 or not _is_parent_alive(parent_pid):
                            break
                finally:
                    kernel32.CloseHandle(handle)
        else:
            while not stop_event.wait(0.5):
                if not _is_parent_alive(parent_pid):
                    break

        if stop_event.is_set():
            return
        _release_process_lock(lock_fd_ref[0])
        lock_fd_ref[0] = None
        _cleanup_pid_file()
        os._exit(0)

    thread = threading.Thread(target=_watch, name="parent-watchdog", daemon=True)
    thread.start()
    return thread


@asynccontextmanager
async def lifespan(_app: FastAPI):
    lock_fd_ref: list[int | None] = [_acquire_process_lock() if _should_acquire_process_lock() else None]
    stop_event = threading.Event()
    raw_parent_pid = os.environ.get("ZEROXCRYP_PARENT_PID", "").strip()
    if raw_parent_pid.isdigit() and int(raw_parent_pid) > 0:
        _start_parent_watchdog(int(raw_parent_pid), lock_fd_ref, stop_event)
    try:
        _ensure_schema_extensions()
        yield
    finally:
        stop_event.set()
        _release_process_lock(lock_fd_ref[0])
        _cleanup_pid_file()


app = FastAPI(title="ZeroXCryp API", version="2.1.0", lifespan=lifespan)


@app.middleware("http")
async def security_headers_middleware(request: Request, call_next):
    if request.url.path.startswith("/api/"):
        x_app_token = request.headers.get("x-app-token")
        if x_app_token is not None:
            if not APP_API_TOKEN or not hmac.compare_digest(x_app_token, APP_API_TOKEN):
                response = JSONResponse(
                    status_code=status.HTTP_401_UNAUTHORIZED,
                    content={"detail": "Token de aplicación inválido."},
                )
                response.headers["Cache-Control"] = "no-store"
                response.headers["X-Content-Type-Options"] = "nosniff"
                return response
    response = await call_next(request)
    response.headers["X-Content-Type-Options"] = "nosniff"
    response.headers["X-Frame-Options"] = "DENY"
    response.headers["Referrer-Policy"] = "no-referrer"
    response.headers["Permissions-Policy"] = "camera=(), microphone=(), geolocation=()"
    if request.url.path.startswith("/api/"):
        response.headers["Cache-Control"] = "no-store"
    forwarded_proto = request.headers.get("x-forwarded-proto", "").split(",")[0].strip().lower()
    if request.url.scheme == "https" or forwarded_proto == "https":
        response.headers["Strict-Transport-Security"] = "max-age=31536000; includeSubDomains"
    return response


def _format_timestamp(value) -> str:
    if isinstance(value, datetime):
        dt = value if value.tzinfo is not None else value.replace(tzinfo=timezone.utc)
        return dt.astimezone(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")
    return str(value)


def _is_android_client(x_client_platform: str | None) -> bool:
    return (x_client_platform or "").strip().lower() == "android"


def _clamp_session_days(days: int | None) -> int:
    if days is None:
        return MIN_SESSION_DAYS
    val = int(days)
    if val <= 0:
        return 0
    return max(MIN_SESSION_DAYS, min(MAX_SESSION_DAYS, val))


def _effective_session_policy(
    session_days_db: int | None, configured: bool, is_android: bool
) -> tuple[int, bool]:
    """Return (effective_session_days, never_expires)."""
    if configured:
        norm = _clamp_session_days(session_days_db)
        if norm == 0:
            return 0, True
        return norm, False
    if is_android:
        return 0, True
    fallback = _clamp_session_days(session_days_db)
    if fallback <= 0:
        fallback = MIN_SESSION_DAYS
    return fallback, False


def database():
    try:
        return mysql.connector.connect(
            host=os.environ.get("MYSQL_HOST", "127.0.0.1"),
            port=int(os.environ.get("MYSQL_PORT", "3306")),
            user=os.environ.get("MYSQL_USER", "zeroxcryp_app"),
            password=os.environ.get("MYSQL_PASSWORD", ""),
            database=os.environ.get("MYSQL_DATABASE", "zeroxcryp"),
            autocommit=False,
            connection_timeout=5,
            client_flags=[mysql.connector.ClientFlag.FOUND_ROWS],
        )
    except (mysql.connector.Error, ValueError) as exc:
        raise HTTPException(status_code=503, detail="La base de datos no está disponible.") from exc


def issue_token(
    user_id: int, session_days: int = MIN_SESSION_DAYS, never_expires: bool = False
) -> str:
    if len(JWT_SECRET) < 32:
        raise HTTPException(status_code=503, detail="Configura JWT_SECRET con al menos 32 caracteres.")
    if never_expires or int(session_days) <= 0:
        return jwt.encode({"sub": str(user_id), "never_expires": True}, JWT_SECRET, algorithm=JWT_ALGORITHM)
    days = max(MIN_SESSION_DAYS, min(MAX_SESSION_DAYS, int(session_days)))
    expires = datetime.now(timezone.utc) + timedelta(days=days)
    return jwt.encode({"sub": str(user_id), "exp": expires}, JWT_SECRET, algorithm=JWT_ALGORITHM)


def require_jwt_config():
    if len(JWT_SECRET) < 32:
        raise HTTPException(status_code=503, detail="El servidor aún no configuró JWT_SECRET.")


def require_vault_master_key() -> str:
    if len(VAULT_MASTER_KEY) < 32:
        raise HTTPException(status_code=503, detail="El servidor aún no configuró VAULT_MASTER_KEY.")
    return VAULT_MASTER_KEY


def _utc_now_naive() -> datetime:
    return datetime.now(timezone.utc).replace(tzinfo=None, microsecond=0)


def _smtp_config() -> dict:
    host = os.environ.get("SMTP_HOST", "").strip()
    raw_port = os.environ.get("SMTP_PORT", "587").strip() or "587"
    try:
        port = int(raw_port)
    except ValueError:
        port = 587
    user = os.environ.get("SMTP_USER", "").strip()
    password = os.environ.get("SMTP_PASSWORD", "")
    from_addr = os.environ.get("SMTP_FROM", "").strip() or user
    use_tls_raw = os.environ.get("SMTP_USE_TLS", "true").strip().lower()
    use_tls = use_tls_raw not in {"0", "false", "no", "off"}
    return {
        "host": host,
        "port": port,
        "user": user,
        "password": password,
        "from_addr": from_addr,
        "use_tls": use_tls,
    }


def _is_smtp_configured() -> bool:
    cfg = _smtp_config()
    return bool(cfg["host"] and cfg["from_addr"])


def _hash_reset_code(user_id: int, code: str) -> str:
    return hmac.new(
        JWT_SECRET.encode("utf-8"),
        f"reset:{user_id}:{code}".encode("utf-8"),
        hashlib.sha256,
    ).hexdigest()


def _send_reset_email(to_email: str, code: str) -> None:
    cfg = _smtp_config()
    msg = EmailMessage()
    msg["Subject"] = "ZeroXCryp - Código de recuperación de contraseña"
    msg["From"] = cfg["from_addr"]
    msg["To"] = to_email
    msg.set_content(
        "Hola,\n\n"
        "Recibimos una solicitud para restablecer la contraseña de tu cuenta en ZeroXCryp.\n\n"
        f"Tu código de verificación de 6 dígitos es: {code}\n\n"
        f"Este código expira en {RESET_CODE_TTL_MINUTES} minutos y tiene un límite de "
        f"{MAX_RESET_CODE_ATTEMPTS} intentos.\n\n"
        "Si no solicitaste este cambio, ignora este correo.\n"
        "Nota: Tus datos cifrados de la bóveda permanecerán intactos.\n"
    )
    context = ssl.create_default_context()
    if cfg["port"] == 465:
        with smtplib.SMTP_SSL(cfg["host"], cfg["port"], timeout=15, context=context) as smtp:
            if cfg["user"] and cfg["password"]:
                smtp.login(cfg["user"], cfg["password"])
            smtp.send_message(msg)
    else:
        with smtplib.SMTP(cfg["host"], cfg["port"], timeout=15) as smtp:
            smtp.ehlo()
            if cfg["use_tls"]:
                smtp.starttls(context=context)
                smtp.ehlo()
            if cfg["user"] and cfg["password"]:
                smtp.login(cfg["user"], cfg["password"])
            smtp.send_message(msg)


def derive_user_vault_key_bytes(vault_salt: str) -> bytes:
    """Legacy v1: derive a per-user 256-bit AES key from VAULT_MASTER_KEY and vault_salt."""
    master_key = require_vault_master_key()
    domain_input = f"zeroxcryp-vault-key-v1:{vault_salt.lower()}".encode("utf-8")
    return hmac.new(master_key.encode("utf-8"), domain_input, hashlib.sha256).digest()


def derive_user_vault_key_b64(vault_salt: str) -> str:
    return base64.urlsafe_b64encode(derive_user_vault_key_bytes(vault_salt)).decode("ascii").rstrip("=")


def derive_user_vault_key(user_phrase: str, vault_salt: str) -> bytes:
    """Derive a 32-byte AES-256 key from user phrase + VAULT_MASTER_KEY + unique vault_salt."""
    master_key = require_vault_master_key()
    salt_domain = f"zeroxcryp-salt-v2:{vault_salt.lower()}".encode("utf-8")
    system_salt = hmac.new(master_key.encode("utf-8"), salt_domain, hashlib.sha256).digest()
    return hashlib.pbkdf2_hmac("sha256", user_phrase.encode("utf-8"), system_salt, 210_000, dklen=32)


def _derive_wrap_key(vault_salt: str) -> bytes:
    master_key = require_vault_master_key()
    wrap_domain = f"zeroxcryp-wrap-v2:{vault_salt.lower()}".encode("utf-8")
    return hmac.new(master_key.encode("utf-8"), wrap_domain, hashlib.sha256).digest()


def wrap_vault_key(raw_key_32: bytes, vault_salt: str) -> tuple[str, str]:
    """Wrap a 32-byte vault key with authenticated AES-GCM using VAULT_MASTER_KEY + vault_salt."""
    if len(raw_key_32) != 32:
        raise ValueError("Vault key must be 32 bytes.")
    wrap_key = _derive_wrap_key(vault_salt)
    nonce = secrets.token_bytes(12)
    aad = f"zeroxcryp-wrap-v2:{vault_salt.lower()}".encode("utf-8")
    wrapped = AESGCM(wrap_key).encrypt(nonce, raw_key_32, aad)
    return base64.b64encode(wrapped).decode("ascii"), base64.b64encode(nonce).decode("ascii")


def unwrap_vault_key(wrapped_b64: str, nonce_b64: str, vault_salt: str) -> bytes:
    """Unwrap a 32-byte vault key wrapped with wrap_vault_key."""
    wrap_key = _derive_wrap_key(vault_salt)
    wrapped = base64.b64decode(wrapped_b64, validate=True)
    nonce = base64.b64decode(nonce_b64, validate=True)
    aad = f"zeroxcryp-wrap-v2:{vault_salt.lower()}".encode("utf-8")
    raw_key = AESGCM(wrap_key).decrypt(nonce, wrapped, aad)
    if len(raw_key) != 32:
        raise ValueError("Unwrapped vault key has invalid length.")
    return raw_key


def _resolve_user_vault_key_b64(row: dict) -> str:
    wrapped = row.get("vault_key_wrapped")
    nonce = row.get("vault_key_wrap_nonce")
    if wrapped and nonce:
        try:
            raw_key = unwrap_vault_key(wrapped, nonce, row["vault_salt"])
        except Exception as exc:
            raise HTTPException(status_code=500, detail="No se pudo descifrar la clave de la bóveda.") from exc
        return base64.urlsafe_b64encode(raw_key).decode("ascii").rstrip("=")
    return derive_user_vault_key_b64(row["vault_salt"])


def generate_vault_check(key_bytes: bytes) -> tuple[str, str]:
    nonce = secrets.token_bytes(12)
    encrypted = AESGCM(key_bytes).encrypt(nonce, b'{"check":"zeroxcryp-vault-check-v1"}', None)
    return base64.b64encode(encrypted).decode("ascii"), base64.b64encode(nonce).decode("ascii")


def current_user(authorization: str | None = Header(default=None)) -> int:
    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Inicia sesión para continuar.")
    raw_token = authorization[7:].strip()
    if not raw_token:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Inicia sesión para continuar.")
    require_jwt_config()
    try:
        payload = jwt.decode(raw_token, JWT_SECRET, algorithms=[JWT_ALGORITHM])
        return int(payload["sub"])
    except (JWTError, KeyError, TypeError, ValueError) as exc:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="La sesión expiró; inicia sesión otra vez.") from exc


class RegisterBody(BaseModel):
    name: str = Field(min_length=1, max_length=120)
    email: EmailStr
    password: str = Field(min_length=12, max_length=256)
    vault_key: str = Field(min_length=8, max_length=256)
    vault_salt: str | None = Field(default=None, pattern=r"^[0-9a-fA-F]{32}$")
    vault_check_ciphertext: str | None = Field(default=None, min_length=24, max_length=128)
    vault_check_nonce: str | None = Field(default=None, min_length=12, max_length=32)


class LoginBody(BaseModel):
    email: EmailStr
    password: str = Field(min_length=1, max_length=256)


class ForgotPasswordBody(BaseModel):
    email: EmailStr


class ResetPasswordBody(BaseModel):
    email: EmailStr
    code: str = Field(min_length=6, max_length=6, pattern=r"^\d{6}$")
    new_password: str = Field(min_length=12, max_length=256)


class ProfileUpdateBody(BaseModel):
    name: str | None = Field(default=None, min_length=1, max_length=120)
    session_days: int | None = Field(default=None, ge=0, le=MAX_SESSION_DAYS)


class ItemBody(BaseModel):
    id: UUID
    item_type: Literal["note", "access"]
    ciphertext: str = Field(min_length=20, max_length=1000000)
    nonce: str = Field(min_length=12, max_length=32)
    card_color: str = Field(pattern=r"^#[0-9A-Fa-f]{6}$")


class ReorderItemsBody(BaseModel):
    kind: Literal["note", "access"]
    ids: list[UUID] = Field(min_length=1, max_length=5000)


@app.get("/api/health")
def health():
    connection = database()
    cursor = None
    try:
        cursor = connection.cursor()
        cursor.execute("SELECT 1")
        cursor.fetchone()
        return {"ok": True}
    finally:
        if cursor is not None:
            cursor.close()
        connection.close()


@app.post("/api/auth/register", status_code=201)
def register(
    body: RegisterBody,
    x_client_platform: str | None = Header(default=None, alias="X-Client-Platform"),
):
    require_jwt_config()
    require_vault_master_key()
    name = body.name.strip()
    if not name:
        raise HTTPException(status_code=422, detail="El nombre no puede estar vacío.")
    email = str(body.email).strip().lower()
    vault_salt = body.vault_salt.lower() if body.vault_salt else secrets.token_hex(16)
    vault_key_bytes = derive_user_vault_key(body.vault_key, vault_salt)
    vault_key_wrapped, vault_key_wrap_nonce = wrap_vault_key(vault_key_bytes, vault_salt)
    vault_key_b64 = base64.urlsafe_b64encode(vault_key_bytes).decode("ascii").rstrip("=")
    if body.vault_check_ciphertext and body.vault_check_nonce:
        vault_check_ciphertext = body.vault_check_ciphertext
        vault_check_nonce = body.vault_check_nonce
    else:
        vault_check_ciphertext, vault_check_nonce = generate_vault_check(vault_key_bytes)
    is_android = _is_android_client(x_client_platform)
    connection = database()
    cursor = None
    try:
        cursor = connection.cursor()
        cursor.execute(
            "INSERT INTO users (name, email, password_hash, vault_salt, vault_check_ciphertext, vault_check_nonce, "
            "vault_key_wrapped, vault_key_wrap_nonce, session_days, session_days_configured) "
            "VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s)",
            (
                name,
                email,
                password_hasher.hash(body.password),
                vault_salt,
                vault_check_ciphertext,
                vault_check_nonce,
                vault_key_wrapped,
                vault_key_wrap_nonce,
                MIN_SESSION_DAYS,
                0,
            ),
        )
        user_id = cursor.lastrowid
        connection.commit()
        effective_days, never_expires = _effective_session_policy(MIN_SESSION_DAYS, False, is_android)
        return {
            "token": issue_token(int(user_id), effective_days, never_expires=never_expires),
            "name": name,
            "email": email,
            "vault_salt": vault_salt,
            "vault_check_ciphertext": vault_check_ciphertext,
            "vault_check_nonce": vault_check_nonce,
            "vault_key_b64": vault_key_b64,
            "session_days": effective_days,
            "session_days_configured": False,
            "session_never_expires": never_expires,
        }
    except mysql.connector.IntegrityError as exc:
        connection.rollback()
        raise HTTPException(status_code=409, detail="Ya existe una cuenta con ese correo.") from exc
    finally:
        if cursor is not None:
            cursor.close()
        connection.close()


@app.post("/api/auth/login")
def login(
    body: LoginBody,
    x_client_platform: str | None = Header(default=None, alias="X-Client-Platform"),
):
    require_jwt_config()
    require_vault_master_key()
    is_android = _is_android_client(x_client_platform)
    connection = database()
    cursor = None
    try:
        cursor = connection.cursor(dictionary=True)
        cursor.execute(
            "SELECT id, name, email, password_hash, vault_salt, vault_check_ciphertext, vault_check_nonce, "
            "vault_key_wrapped, vault_key_wrap_nonce, session_days, session_days_configured, "
            "failed_login_attempts, locked_at "
            "FROM users WHERE email = %s",
            (str(body.email).strip().lower(),),
        )
        row = cursor.fetchone()
        cursor.close()
        cursor = None
        if row is None:
            raise HTTPException(status_code=401, detail="Correo o contraseña incorrectos.")
        if row.get("locked_at") is not None:
            raise HTTPException(status_code=423, detail=LOCKED_ACCOUNT_MESSAGE)
        try:
            password_hasher.verify(row["password_hash"], body.password)
        except (VerifyMismatchError, VerificationError, InvalidHashError) as exc:
            now_utc = _utc_now_naive()
            cursor = connection.cursor(dictionary=True)
            cursor.execute(
                "UPDATE users "
                "SET locked_at = CASE WHEN failed_login_attempts + 1 >= %s THEN COALESCE(locked_at, %s) ELSE locked_at END, "
                "    failed_login_attempts = failed_login_attempts + 1 "
                "WHERE id = %s",
                (MAX_FAILED_LOGINS, now_utc, row["id"]),
            )
            cursor.execute(
                "SELECT failed_login_attempts, locked_at FROM users WHERE id = %s",
                (row["id"],),
            )
            updated_state = cursor.fetchone() or {}
            connection.commit()
            attempts = int(updated_state.get("failed_login_attempts") or (int(row.get("failed_login_attempts") or 0) + 1))
            if updated_state.get("locked_at") is not None or attempts >= MAX_FAILED_LOGINS:
                raise HTTPException(status_code=423, detail=LOCKED_ACCOUNT_MESSAGE) from exc
            remaining = MAX_FAILED_LOGINS - attempts
            intento_word = "intento" if remaining == 1 else "intentos"
            raise HTTPException(
                status_code=401,
                detail=f"Correo o contraseña incorrectos. Te quedan {remaining} {intento_word} antes del bloqueo.",
            ) from exc
        needs_rehash = password_hasher.check_needs_rehash(row["password_hash"])
        if needs_rehash or int(row.get("failed_login_attempts") or 0) > 0:
            cursor = connection.cursor()
            if needs_rehash:
                cursor.execute(
                    "UPDATE users SET password_hash = %s, failed_login_attempts = 0, locked_at = NULL WHERE id = %s",
                    (password_hasher.hash(body.password), row["id"]),
                )
            else:
                cursor.execute(
                    "UPDATE users SET failed_login_attempts = 0, locked_at = NULL WHERE id = %s",
                    (row["id"],),
                )
            connection.commit()
        configured = bool(row.get("session_days_configured", 0))
        effective_days, never_expires = _effective_session_policy(
            row.get("session_days"), configured, is_android
        )
        return {
            "token": issue_token(int(row["id"]), effective_days, never_expires=never_expires),
            "name": row["name"],
            "email": row["email"],
            "vault_salt": row["vault_salt"],
            "vault_check_ciphertext": row["vault_check_ciphertext"],
            "vault_check_nonce": row["vault_check_nonce"],
            "vault_key_b64": _resolve_user_vault_key_b64(row),
            "session_days": effective_days,
            "session_days_configured": configured,
            "session_never_expires": never_expires,
        }
    finally:
        if cursor is not None:
            cursor.close()
        connection.close()


@app.post("/api/auth/forgot-password")
def forgot_password(body: ForgotPasswordBody):
    require_jwt_config()
    if not _is_smtp_configured():
        raise HTTPException(
            status_code=503,
            detail="El envío de correo (SMTP) aún no está configurado en el servidor. Configura SMTP_* en .env o usa scripts/admin_cli.py.",
        )
    email = str(body.email).strip().lower()
    connection = database()
    cursor = None
    try:
        cursor = connection.cursor(dictionary=True)
        cursor.execute("SELECT id, email FROM users WHERE email = %s", (email,))
        row = cursor.fetchone()
        if row is not None:
            user_id = int(row["id"])
            code = f"{secrets.randbelow(1_000_000):06d}"
            code_hash = _hash_reset_code(user_id, code)
            expires_at = _utc_now_naive() + timedelta(minutes=RESET_CODE_TTL_MINUTES)
            cursor.execute(
                "UPDATE users "
                "SET reset_code_hash = %s, reset_code_expires_at = %s, reset_code_attempts = 0 "
                "WHERE id = %s",
                (code_hash, expires_at, user_id),
            )
            connection.commit()
            try:
                _send_reset_email(row["email"], code)
            except Exception as exc:
                cursor.execute(
                    "UPDATE users "
                    "SET reset_code_hash = NULL, reset_code_expires_at = NULL, reset_code_attempts = 0 "
                    "WHERE id = %s",
                    (user_id,),
                )
                connection.commit()
                raise HTTPException(
                    status_code=503,
                    detail="No se pudo enviar el correo de recuperación en este momento. Intenta más tarde.",
                ) from exc
        return {
            "ok": True,
            "message": "Si el correo está registrado, enviamos un código de 6 dígitos (expira en 15 minutos).",
        }
    finally:
        if cursor is not None:
            cursor.close()
        connection.close()


@app.post("/api/auth/reset-password")
def reset_password(body: ResetPasswordBody):
    require_jwt_config()
    email = str(body.email).strip().lower()
    connection = database()
    cursor = None
    try:
        cursor = connection.cursor(dictionary=True)
        cursor.execute(
            "SELECT id, reset_code_hash, reset_code_expires_at, reset_code_attempts "
            "FROM users WHERE email = %s",
            (email,),
        )
        row = cursor.fetchone()
        if row is None or not row.get("reset_code_hash") or row.get("reset_code_expires_at") is None:
            raise HTTPException(status_code=400, detail="Código de recuperación inválido o expirado.")

        user_id = int(row["id"])
        attempts = int(row.get("reset_code_attempts") or 0)
        expires_at = row["reset_code_expires_at"]
        if isinstance(expires_at, datetime) and expires_at.tzinfo is not None:
            expires_at = expires_at.astimezone(timezone.utc).replace(tzinfo=None)

        if attempts >= MAX_RESET_CODE_ATTEMPTS:
            cursor.execute(
                "UPDATE users SET reset_code_hash = NULL, reset_code_expires_at = NULL, reset_code_attempts = 0 WHERE id = %s",
                (user_id,),
            )
            connection.commit()
            raise HTTPException(status_code=400, detail="El código alcanzó el máximo de intentos. Solicita uno nuevo.")

        if expires_at < _utc_now_naive():
            cursor.execute(
                "UPDATE users SET reset_code_hash = NULL, reset_code_expires_at = NULL, reset_code_attempts = 0 WHERE id = %s",
                (user_id,),
            )
            connection.commit()
            raise HTTPException(status_code=400, detail="El código de recuperación expiró. Solicita uno nuevo.")

        expected_hash = str(row["reset_code_hash"])
        provided_hash = _hash_reset_code(user_id, body.code)
        if not hmac.compare_digest(expected_hash, provided_hash):
            new_attempts = attempts + 1
            if new_attempts >= MAX_RESET_CODE_ATTEMPTS:
                cursor.execute(
                    "UPDATE users "
                    "SET reset_code_hash = NULL, reset_code_expires_at = NULL, reset_code_attempts = 0 "
                    "WHERE id = %s",
                    (user_id,),
                )
                connection.commit()
                raise HTTPException(status_code=400, detail="Demasiados intentos incorrectos. Solicita un nuevo código.")
            cursor.execute(
                "UPDATE users SET reset_code_attempts = %s WHERE id = %s",
                (new_attempts, user_id),
            )
            connection.commit()
            remaining = MAX_RESET_CODE_ATTEMPTS - new_attempts
            intento_word = "intento" if remaining == 1 else "intentos"
            raise HTTPException(
                status_code=400,
                detail=f"Código de recuperación incorrecto. Te quedan {remaining} {intento_word}.",
            )

        # Update ONLY the login password hash and unlock fields.
        # Keep vault_salt, vault_key_wrapped, and vault_key_wrap_nonce intact!
        new_hash = password_hasher.hash(body.new_password)
        cursor.execute(
            "UPDATE users "
            "SET password_hash = %s, "
            "    failed_login_attempts = 0, "
            "    locked_at = NULL, "
            "    reset_code_hash = NULL, "
            "    reset_code_expires_at = NULL, "
            "    reset_code_attempts = 0 "
            "WHERE id = %s",
            (new_hash, user_id),
        )
        connection.commit()
        return {
            "ok": True,
            "message": "Contraseña actualizada y cuenta desbloqueada. Ya puedes iniciar sesión.",
        }
    finally:
        if cursor is not None:
            cursor.close()
        connection.close()


def _get_user_profile(user_id: int, is_android: bool = False) -> dict:
    connection = database()
    cursor = None
    try:
        cursor = connection.cursor(dictionary=True)
        cursor.execute(
            "SELECT id, name, email, vault_salt, vault_check_ciphertext, vault_check_nonce, "
            "vault_key_wrapped, vault_key_wrap_nonce, session_days, session_days_configured, created_at "
            "FROM users WHERE id = %s",
            (user_id,),
        )
        row = cursor.fetchone()
        if row is None:
            raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Usuario no encontrado.")
        configured = bool(row.get("session_days_configured", 0))
        effective_days, never_expires = _effective_session_policy(
            row.get("session_days"), configured, is_android
        )
        return {
            "id": int(row["id"]),
            "name": row["name"],
            "email": row["email"],
            "vault_salt": row["vault_salt"],
            "vault_check_ciphertext": row["vault_check_ciphertext"],
            "vault_check_nonce": row["vault_check_nonce"],
            "vault_key_b64": _resolve_user_vault_key_b64(row),
            "session_days": effective_days,
            "session_days_configured": configured,
            "session_never_expires": never_expires,
            "created_at": _format_timestamp(row["created_at"]),
        }
    finally:
        if cursor is not None:
            cursor.close()
        connection.close()


@app.get("/api/auth/me")
def auth_me(
    user_id: int = Depends(current_user),
    x_client_platform: str | None = Header(default=None, alias="X-Client-Platform"),
):
    return _get_user_profile(user_id, is_android=_is_android_client(x_client_platform))


@app.get("/api/profile")
def get_profile(
    user_id: int = Depends(current_user),
    x_client_platform: str | None = Header(default=None, alias="X-Client-Platform"),
):
    return _get_user_profile(user_id, is_android=_is_android_client(x_client_platform))


@app.patch("/api/profile")
@app.put("/api/profile")
def update_profile(
    body: ProfileUpdateBody,
    user_id: int = Depends(current_user),
    x_client_platform: str | None = Header(default=None, alias="X-Client-Platform"),
):
    updates = []
    params: list = []
    if body.name is not None:
        clean_name = body.name.strip()
        if not clean_name:
            raise HTTPException(status_code=422, detail="El nombre no puede estar vacío.")
        updates.append("name = %s")
        params.append(clean_name)
    if body.session_days is not None:
        updates.append("session_days = %s")
        params.append(_clamp_session_days(body.session_days))
        updates.append("session_days_configured = 1")

    if updates:
        connection = database()
        cursor = None
        try:
            cursor = connection.cursor()
            params.append(user_id)
            cursor.execute(f"UPDATE users SET {', '.join(updates)} WHERE id = %s", tuple(params))
            connection.commit()
        finally:
            if cursor is not None:
                cursor.close()
            connection.close()

    profile = _get_user_profile(user_id, is_android=_is_android_client(x_client_platform))
    if body.session_days is not None:
        profile["token"] = issue_token(
            user_id, profile["session_days"], never_expires=profile["session_never_expires"]
        )
    return profile


@app.get("/api/items")
def list_items(user_id: int = Depends(current_user)):
    connection = database()
    cursor = None
    try:
        cursor = connection.cursor(dictionary=True)
        cursor.execute(
            "SELECT id, item_type, ciphertext, nonce, card_color, sort_order, created_at, updated_at "
            "FROM vault_items WHERE user_id = %s ORDER BY sort_order ASC, updated_at DESC, id DESC",
            (user_id,),
        )
        rows = cursor.fetchall()
        return [
            {
                **row,
                "id": str(row["id"]),
                "sort_order": int(row["sort_order"]),
                "created_at": _format_timestamp(row["created_at"]),
                "updated_at": _format_timestamp(row["updated_at"]),
            }
            for row in rows
        ]
    finally:
        if cursor is not None:
            cursor.close()
        connection.close()


@app.put("/api/items/reorder")
@app.patch("/api/items/reorder")
def reorder_items(body: ReorderItemsBody, user_id: int = Depends(current_user)):
    ordered_ids = list(dict.fromkeys(str(item_id) for item_id in body.ids))
    connection = database()
    cursor = None
    try:
        cursor = connection.cursor()
        cursor.executemany(
            "UPDATE vault_items SET sort_order = %s, updated_at = updated_at "
            "WHERE id = %s AND user_id = %s AND item_type = %s",
            [(index, item_id, user_id, body.kind) for index, item_id in enumerate(ordered_ids)],
        )
        connection.commit()
        return {"ok": True, "count": len(ordered_ids)}
    except mysql.connector.Error:
        connection.rollback()
        raise
    finally:
        if cursor is not None:
            cursor.close()
        connection.close()


@app.post("/api/items", status_code=201)
def create_item(body: ItemBody, user_id: int = Depends(current_user)):
    connection = database()
    cursor = None
    try:
        cursor = connection.cursor()
        cursor.execute(
            "INSERT INTO vault_items (id, user_id, item_type, ciphertext, nonce, card_color) VALUES (%s, %s, %s, %s, %s, %s)",
            (str(body.id), user_id, body.item_type, body.ciphertext, body.nonce, body.card_color.upper()),
        )
        connection.commit()
        return {"ok": True}
    except mysql.connector.IntegrityError as exc:
        connection.rollback()
        raise HTTPException(status_code=409, detail="Ese registro ya existe.") from exc
    finally:
        if cursor is not None:
            cursor.close()
        connection.close()


@app.put("/api/items/{item_id}")
def update_item(item_id: UUID, body: ItemBody, user_id: int = Depends(current_user)):
    if item_id != body.id:
        raise HTTPException(status_code=400, detail="El identificador no coincide.")
    connection = database()
    cursor = None
    try:
        cursor = connection.cursor()
        cursor.execute(
            "UPDATE vault_items SET item_type = %s, ciphertext = %s, nonce = %s, card_color = %s "
            "WHERE id = %s AND user_id = %s",
            (body.item_type, body.ciphertext, body.nonce, body.card_color.upper(), str(item_id), user_id),
        )
        changed = cursor.rowcount
        connection.commit()
        if changed == 0:
            raise HTTPException(status_code=404, detail="No se encontró el registro.")
        return {"ok": True}
    finally:
        if cursor is not None:
            cursor.close()
        connection.close()


@app.delete("/api/items/{item_id}", status_code=204)
def delete_item(item_id: UUID, user_id: int = Depends(current_user)):
    connection = database()
    cursor = None
    try:
        cursor = connection.cursor()
        cursor.execute("DELETE FROM vault_items WHERE id = %s AND user_id = %s", (str(item_id), user_id))
        changed = cursor.rowcount
        connection.commit()
        if changed == 0:
            raise HTTPException(status_code=404, detail="No se encontró el registro.")
    finally:
        if cursor is not None:
            cursor.close()
        connection.close()


def _resolve_android_apk_path() -> Path | None:
    for candidate in (DOWNLOADS_APK_PATH, ANDROID_APK_PATH):
        if candidate.is_file():
            return candidate
    return None


@app.api_route("/api/download/android", methods=["GET", "HEAD"], include_in_schema=False)
def download_android_apk():
    apk_path = _resolve_android_apk_path()
    if apk_path is None:
        raise HTTPException(
            status_code=404,
            detail="El archivo APK de Android no está disponible en el servidor.",
        )
    return FileResponse(
        apk_path,
        media_type="application/vnd.android.package-archive",
        filename="ZeroXCryp.apk",
    )


@app.get("/", include_in_schema=False)
def home():
    return FileResponse(WEB / "index.html", headers={"Cache-Control": "no-cache"})


@app.get("/{asset_path:path}", include_in_schema=False)
def web_asset(asset_path: str):
    candidate = (WEB / asset_path).resolve()
    if WEB.resolve() not in candidate.parents or not candidate.is_file():
        raise HTTPException(status_code=404, detail="No se encontró el recurso.")
    return FileResponse(candidate, headers={"Cache-Control": "no-cache"})
