import argparse
import getpass
import os
import sys
from pathlib import Path

import mysql.connector
from argon2 import PasswordHasher

ROOT = Path(__file__).resolve().parents[1]
SCHEMA_PATH = ROOT / "database" / "schema.sql"
password_hasher = PasswordHasher(time_cost=3, memory_cost=65536, parallelism=2)


def _load_dotenv(path: Path) -> None:
    """Load environment variables from a .env file without overriding existing ones."""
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


def _mysql_config() -> dict:
    """Return MySQL connection parameters from environment variables."""
    return {
        "host": os.environ.get("MYSQL_HOST", "127.0.0.1"),
        "port": int(os.environ.get("MYSQL_PORT", "3306")),
        "user": os.environ.get("MYSQL_USER", "zeroxcryp_app"),
        "password": os.environ.get("MYSQL_PASSWORD", ""),
        "database": os.environ.get("MYSQL_DATABASE", "zeroxcryp"),
    }


def _connect_db(include_database: bool = True):
    """Open a MySQL connection using the configured .env settings."""
    cfg = _mysql_config()
    kwargs = {
        "host": cfg["host"],
        "port": cfg["port"],
        "user": cfg["user"],
        "password": cfg["password"],
        "autocommit": False,
        "connection_timeout": 5,
        "client_flags": [mysql.connector.ClientFlag.FOUND_ROWS],
    }
    if include_database:
        kwargs["database"] = cfg["database"]
    return mysql.connector.connect(**kwargs)


def _split_sql_statements(sql_text: str) -> list[str]:
    """Split a SQL script into non-empty executable statements."""
    statements: list[str] = []
    current: list[str] = []
    for line in sql_text.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("--"):
            continue
        current.append(line)
        if stripped.endswith(";"):
            stmt = "\n".join(current).strip().rstrip(";").strip()
            if stmt:
                statements.append(stmt)
            current = []
    tail = "\n".join(current).strip().rstrip(";").strip()
    if tail:
        statements.append(tail)
    return statements


def check_db() -> int:
    """Test MySQL connection and display user and vault_item counts."""
    cfg = _mysql_config()
    print(f"Probando conexion a MySQL en {cfg['host']}:{cfg['port']}/{cfg['database']} ...")
    conn = None
    cursor = None
    try:
        conn = _connect_db(include_database=True)
        cursor = conn.cursor()
        cursor.execute("SELECT COUNT(*) FROM users")
        users_count = cursor.fetchone()[0]
        cursor.execute("SELECT COUNT(*) FROM vault_items")
        items_count = cursor.fetchone()[0]
        print("Conexion MySQL: OK")
        print(f"Usuarios registrados: {users_count}")
        print(f"Elementos en boveda: {items_count}")
        return 0
    except (mysql.connector.Error, ValueError) as exc:
        print(f"Error de conexion MySQL: {exc}")
        return 1
    finally:
        if cursor is not None:
            cursor.close()
        if conn is not None:
            conn.close()


def apply_schema() -> int:
    """Verify or apply database/schema.sql safely without deleting existing data."""
    if not SCHEMA_PATH.is_file():
        print(f"No se encontro el archivo de esquema: {SCHEMA_PATH}")
        return 1

    cfg = _mysql_config()
    print(f"Aplicando/verificando esquema en {cfg['host']}:{cfg['port']} ...")
    sql_text = SCHEMA_PATH.read_text(encoding="utf-8")
    statements = _split_sql_statements(sql_text)
    if not statements:
        print("El archivo schema.sql no contiene sentencias ejecutables.")
        return 1

    conn = None
    cursor = None
    try:
        conn = _connect_db(include_database=False)
        cursor = conn.cursor()
        for stmt in statements:
            cursor.execute(stmt)
        cursor.execute(
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
            "WHERE TABLE_SCHEMA = %s AND TABLE_NAME = 'users' AND COLUMN_NAME = 'session_days'",
            (cfg["database"],),
        )
        if cursor.fetchone()[0] == 0:
            cursor.execute(
                f"ALTER TABLE `{cfg['database']}`.`users` "
                "ADD COLUMN session_days INT NOT NULL DEFAULT 1 AFTER vault_check_nonce"
            )
        cursor.execute(
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
            "WHERE TABLE_SCHEMA = %s AND TABLE_NAME = 'users' AND COLUMN_NAME = 'session_days_configured'",
            (cfg["database"],),
        )
        if cursor.fetchone()[0] == 0:
            cursor.execute(
                f"ALTER TABLE `{cfg['database']}`.`users` "
                "ADD COLUMN session_days_configured TINYINT(1) NOT NULL DEFAULT 0 AFTER session_days"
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
                (cfg["database"], col_name),
            )
            if cursor.fetchone()[0] == 0:
                cursor.execute(
                    f"ALTER TABLE `{cfg['database']}`.`users` ADD COLUMN {col_name} {col_def}"
                )
        cursor.execute(
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
            "WHERE TABLE_SCHEMA = %s AND TABLE_NAME = 'users' AND COLUMN_NAME = 'vault_key_wrapped'",
            (cfg["database"],),
        )
        if cursor.fetchone()[0] == 0:
            cursor.execute(
                f"ALTER TABLE `{cfg['database']}`.`users` "
                "ADD COLUMN vault_key_wrapped TEXT NULL AFTER vault_check_nonce"
            )
        cursor.execute(
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
            "WHERE TABLE_SCHEMA = %s AND TABLE_NAME = 'users' AND COLUMN_NAME = 'vault_key_wrap_nonce'",
            (cfg["database"],),
        )
        if cursor.fetchone()[0] == 0:
            cursor.execute(
                f"ALTER TABLE `{cfg['database']}`.`users` "
                "ADD COLUMN vault_key_wrap_nonce VARCHAR(64) NULL AFTER vault_key_wrapped"
            )
        cursor.execute(
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
            "WHERE TABLE_SCHEMA = %s AND TABLE_NAME = 'vault_items' AND COLUMN_NAME = 'sort_order'",
            (cfg["database"],),
        )
        if cursor.fetchone()[0] == 0:
            cursor.execute(
                f"ALTER TABLE `{cfg['database']}`.`vault_items` "
                "ADD COLUMN sort_order INT NOT NULL DEFAULT 0 AFTER card_color"
            )
        conn.commit()
        print("Esquema verificado/aplicado correctamente.")
        return 0
    except (mysql.connector.Error, ValueError) as exc:
        if conn is not None:
            conn.rollback()
        print(f"Error al aplicar esquema MySQL: {exc}")
        return 1
    finally:
        if cursor is not None:
            cursor.close()
        if conn is not None:
            conn.close()


def list_users() -> None:
    """List registered users without displaying any password hashes or vault keys."""
    conn = None
    cursor = None
    try:
        conn = _connect_db(include_database=True)
        cursor = conn.cursor(dictionary=True)
        cursor.execute("SELECT id, name, email, created_at FROM users ORDER BY id ASC")
        rows = cursor.fetchall()
        if not rows:
            print("No hay usuarios registrados.")
            return
        print("")
        print(f"{'ID':<6} {'NOMBRE':<24} {'EMAIL':<34} {'CREADO'}")
        print("-" * 90)
        for row in rows:
            created = str(row["created_at"])
            name = str(row["name"])[:22]
            email = str(row["email"])[:32]
            print(f"{row['id']:<6} {name:<24} {email:<34} {created}")
        print("")
    except (mysql.connector.Error, ValueError) as exc:
        print(f"Error al listar usuarios: {exc}")
    finally:
        if cursor is not None:
            cursor.close()
        if conn is not None:
            conn.close()


def reset_user_password() -> None:
    """Reset a user's login password hash using Argon2id."""
    email = input("Email del usuario a recuperar: ").strip().lower()
    if not email:
        print("Email vacio. Operacion cancelada.")
        return

    conn = None
    cursor = None
    try:
        conn = _connect_db(include_database=True)
        cursor = conn.cursor(dictionary=True)
        cursor.execute("SELECT id, name, email FROM users WHERE email = %s", (email,))
        user = cursor.fetchone()
        if not user:
            print(f"No existe ningun usuario con el email: {email}")
            return

        print("")
        print(f"Usuario encontrado: {user['name']} ({user['email']}, ID {user['id']})")
        print("AVISO IMPORTANTE (Zero-Knowledge):")
        print("Restablecer la contrasena de acceso solo permite iniciar sesion nuevamente.")
        print("La clave de cifrado de la boveda (vault_key) es zero-knowledge y NO se puede")
        print("recuperar si el usuario la olvido.")
        print("")

        new_password = getpass.getpass("Nueva contrasena de acceso (minimo 12 caracteres): ")
        if len(new_password) < 12 or len(new_password) > 256:
            print("La contrasena debe tener entre 12 y 256 caracteres. Operacion cancelada.")
            return

        confirm_password = getpass.getpass("Confirmar nueva contrasena: ")
        if new_password != confirm_password:
            print("Las contrasenas no coinciden. Operacion cancelada.")
            return

        new_hash = password_hasher.hash(new_password)
        cursor.execute(
            "UPDATE users "
            "SET password_hash = %s, "
            "    failed_login_attempts = 0, "
            "    locked_at = NULL, "
            "    reset_code_hash = NULL, "
            "    reset_code_expires_at = NULL, "
            "    reset_code_attempts = 0 "
            "WHERE id = %s",
            (new_hash, user["id"]),
        )
        conn.commit()
        print(f"Contrasena de acceso actualizada y cuenta desbloqueada para {user['email']}.")
    except (mysql.connector.Error, ValueError) as exc:
        if conn is not None:
            conn.rollback()
        print(f"Error al actualizar contrasena: {exc}")
    finally:
        if cursor is not None:
            cursor.close()
        if conn is not None:
            conn.close()


def delete_user() -> None:
    """Delete a user and all of their vault items after explicit confirmation."""
    email = input("Email del usuario a eliminar: ").strip().lower()
    if not email:
        print("Email vacio. Operacion cancelada.")
        return

    conn = None
    cursor = None
    try:
        conn = _connect_db(include_database=True)
        cursor = conn.cursor(dictionary=True)
        cursor.execute("SELECT id, name, email FROM users WHERE email = %s", (email,))
        user = cursor.fetchone()
        if not user:
            print(f"No existe ningun usuario con el email: {email}")
            return

        cursor.execute("SELECT COUNT(*) AS total FROM vault_items WHERE user_id = %s", (user["id"],))
        item_count = cursor.fetchone()["total"]

        print("")
        print(f"ATENCION: Vas a eliminar al usuario {user['name']} ({user['email']}, ID {user['id']})")
        print(f"Se eliminaran permanentemente sus {item_count} elementos en boveda.")
        confirm = input("Escribe ELIMINAR para confirmar: ").strip()
        if confirm != "ELIMINAR":
            print("Confirmacion incorrecta. Operacion cancelada.")
            return

        cursor.execute("DELETE FROM users WHERE id = %s", (user["id"],))
        conn.commit()
        print(f"Usuario {user['email']} y sus elementos eliminados.")
    except (mysql.connector.Error, ValueError) as exc:
        if conn is not None:
            conn.rollback()
        print(f"Error al eliminar usuario: {exc}")
    finally:
        if cursor is not None:
            cursor.close()
        if conn is not None:
            conn.close()


def interactive_menu() -> int:
    """Run the interactive user and database management submenu."""
    while True:
        cfg = _mysql_config()
        print("")
        print("============================================================")
        print("  ZeroXCryp - Gestion y Recuperacion de Usuarios")
        print(f"  MySQL: {cfg['host']}:{cfg['port']}/{cfg['database']}")
        print("============================================================")
        print("  1. Listar usuarios")
        print("  2. Recuperar / restablecer contrasena de acceso")
        print("  3. Eliminar usuario y sus items")
        print("  4. Verificar / aplicar database/schema.sql")
        print("  5. Probar conexion MySQL y ver conteo")
        print("  0. Volver al menu principal")
        print("")
        choice = input("Selecciona una opcion [0-5]: ").strip()

        if choice == "1":
            list_users()
        elif choice == "2":
            reset_user_password()
        elif choice == "3":
            delete_user()
        elif choice == "4":
            apply_schema()
        elif choice == "5":
            check_db()
        elif choice == "0":
            return 0
        else:
            print("Opcion no valida.")


def main() -> int:
    """CLI entry point for ZeroXCryp Windows administration."""
    _load_dotenv(ROOT / ".env")

    parser = argparse.ArgumentParser(description="ZeroXCryp admin CLI")
    parser.add_argument("--check-db", action="store_true", help="Probar conexion MySQL y mostrar conteos")
    parser.add_argument("--apply-schema", action="store_true", help="Verificar/aplicar database/schema.sql")
    args = parser.parse_args()

    if args.check_db:
        return check_db()
    if args.apply_schema:
        return apply_schema()
    return interactive_menu()


if __name__ == "__main__":
    sys.exit(main())
