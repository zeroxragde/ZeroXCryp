import os
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Literal
from uuid import UUID

import mysql.connector
from argon2 import PasswordHasher
from argon2.exceptions import InvalidHashError, VerificationError, VerifyMismatchError
from fastapi import Depends, FastAPI, Header, HTTPException, status
from fastapi.responses import FileResponse
from jose import JWTError, jwt
from pydantic import BaseModel, EmailStr, Field

ROOT = Path(__file__).resolve().parents[1]
WEB = ROOT / "web"
JWT_SECRET = os.environ.get("JWT_SECRET", "")
JWT_ALGORITHM = "HS256"
TOKEN_MINUTES = 60 * 12
password_hasher = PasswordHasher(time_cost=3, memory_cost=65536, parallelism=2)

app = FastAPI(title="ZeroXCryp API", version="2.0.0")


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
        )
    except mysql.connector.Error as exc:
        raise HTTPException(status_code=503, detail="La base de datos no está disponible.") from exc


def issue_token(user_id: int) -> str:
    if len(JWT_SECRET) < 32:
        raise HTTPException(status_code=503, detail="Configura JWT_SECRET con al menos 32 caracteres.")
    expires = datetime.now(timezone.utc) + timedelta(minutes=TOKEN_MINUTES)
    return jwt.encode({"sub": str(user_id), "exp": expires}, JWT_SECRET, algorithm=JWT_ALGORITHM)


def require_jwt_config():
    if len(JWT_SECRET) < 32:
        raise HTTPException(status_code=503, detail="El servidor aún no configuró JWT_SECRET.")


def current_user(authorization: str | None = Header(default=None)) -> int:
    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Inicia sesión para continuar.")
    try:
        payload = jwt.decode(authorization[7:], JWT_SECRET, algorithms=[JWT_ALGORITHM])
        return int(payload["sub"])
    except (JWTError, KeyError, TypeError, ValueError) as exc:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="La sesión expiró; inicia sesión otra vez.") from exc


class RegisterBody(BaseModel):
    name: str = Field(min_length=1, max_length=120)
    email: EmailStr
    password: str = Field(min_length=12, max_length=256)
    vault_salt: str = Field(pattern=r"^[0-9a-fA-F]{32}$")
    vault_check_ciphertext: str = Field(min_length=24, max_length=128)
    vault_check_nonce: str = Field(min_length=12, max_length=32)


class LoginBody(BaseModel):
    email: EmailStr
    password: str = Field(min_length=1, max_length=256)


class ItemBody(BaseModel):
    id: UUID
    item_type: Literal["note", "access"]
    ciphertext: str = Field(min_length=20, max_length=1000000)
    nonce: str = Field(min_length=12, max_length=32)
    card_color: str = Field(pattern=r"^#[0-9A-Fa-f]{6}$")


@app.get("/api/health")
def health():
    connection = database()
    try:
        cursor = connection.cursor()
        cursor.execute("SELECT 1")
        cursor.fetchone()
        cursor.close()
        return {"ok": True}
    finally:
        connection.close()


@app.post("/api/auth/register", status_code=201)
def register(body: RegisterBody):
    require_jwt_config()
    email = str(body.email).strip().lower()
    connection = database()
    try:
        cursor = connection.cursor()
        cursor.execute(
            "INSERT INTO users (name, email, password_hash, vault_salt, vault_check_ciphertext, vault_check_nonce) "
            "VALUES (%s, %s, %s, %s, %s, %s)",
            (body.name.strip(), email, password_hasher.hash(body.password), body.vault_salt.lower(), body.vault_check_ciphertext, body.vault_check_nonce),
        )
        user_id = cursor.lastrowid
        connection.commit()
        return {"token": issue_token(user_id), "name": body.name.strip(), "email": email, "vault_salt": body.vault_salt.lower()}
    except mysql.connector.IntegrityError as exc:
        connection.rollback()
        raise HTTPException(status_code=409, detail="Ya existe una cuenta con ese correo.") from exc
    finally:
        connection.close()


@app.post("/api/auth/login")
def login(body: LoginBody):
    require_jwt_config()
    connection = database()
    try:
        cursor = connection.cursor(dictionary=True)
        cursor.execute("SELECT id, name, email, password_hash, vault_salt, vault_check_ciphertext, vault_check_nonce FROM users WHERE email = %s", (str(body.email).strip().lower(),))
        row = cursor.fetchone()
        cursor.close()
        if row is None:
            raise HTTPException(status_code=401, detail="Correo o contraseña incorrectos.")
        try:
            password_hasher.verify(row["password_hash"], body.password)
        except (VerifyMismatchError, VerificationError, InvalidHashError) as exc:
            raise HTTPException(status_code=401, detail="Correo o contraseña incorrectos.") from exc
        if password_hasher.check_needs_rehash(row["password_hash"]):
            cursor = connection.cursor()
            cursor.execute("UPDATE users SET password_hash = %s WHERE id = %s", (password_hasher.hash(body.password), row["id"]))
            connection.commit()
        return {
            "token": issue_token(row["id"]),
            "name": row["name"],
            "email": row["email"],
            "vault_salt": row["vault_salt"],
            "vault_check_ciphertext": row["vault_check_ciphertext"],
            "vault_check_nonce": row["vault_check_nonce"],
        }
    finally:
        connection.close()


@app.get("/api/items")
def list_items(user_id: int = Depends(current_user)):
    connection = database()
    try:
        cursor = connection.cursor(dictionary=True)
        cursor.execute(
            "SELECT id, item_type, ciphertext, nonce, card_color, created_at, updated_at "
            "FROM vault_items WHERE user_id = %s ORDER BY updated_at DESC",
            (user_id,),
        )
        rows = cursor.fetchall()
        cursor.close()
        return [
            {
                **row,
                "id": str(row["id"]),
                "created_at": row["created_at"].isoformat(),
                "updated_at": row["updated_at"].isoformat(),
            }
            for row in rows
        ]
    finally:
        connection.close()


@app.post("/api/items", status_code=201)
def create_item(body: ItemBody, user_id: int = Depends(current_user)):
    connection = database()
    try:
        cursor = connection.cursor()
        cursor.execute(
            "INSERT INTO vault_items (id, user_id, item_type, ciphertext, nonce, card_color) VALUES (%s, %s, %s, %s, %s, %s)",
            (str(body.id), user_id, body.item_type, body.ciphertext, body.nonce, body.card_color.upper()),
        )
        connection.commit()
        cursor.close()
        return {"ok": True}
    except mysql.connector.IntegrityError as exc:
        connection.rollback()
        raise HTTPException(status_code=409, detail="Ese registro ya existe.") from exc
    finally:
        connection.close()


@app.put("/api/items/{item_id}")
def update_item(item_id: UUID, body: ItemBody, user_id: int = Depends(current_user)):
    if item_id != body.id:
        raise HTTPException(status_code=400, detail="El identificador no coincide.")
    connection = database()
    try:
        cursor = connection.cursor()
        cursor.execute(
            "UPDATE vault_items SET item_type = %s, ciphertext = %s, nonce = %s, card_color = %s "
            "WHERE id = %s AND user_id = %s",
            (body.item_type, body.ciphertext, body.nonce, body.card_color.upper(), str(item_id), user_id),
        )
        changed = cursor.rowcount
        connection.commit()
        cursor.close()
        if changed == 0:
            raise HTTPException(status_code=404, detail="No se encontró el registro.")
        return {"ok": True}
    finally:
        connection.close()


@app.delete("/api/items/{item_id}", status_code=204)
def delete_item(item_id: UUID, user_id: int = Depends(current_user)):
    connection = database()
    try:
        cursor = connection.cursor()
        cursor.execute("DELETE FROM vault_items WHERE id = %s AND user_id = %s", (str(item_id), user_id))
        changed = cursor.rowcount
        connection.commit()
        cursor.close()
        if changed == 0:
            raise HTTPException(status_code=404, detail="No se encontró el registro.")
    finally:
        connection.close()


@app.get("/", include_in_schema=False)
def home():
    return FileResponse(WEB / "index.html")


@app.get("/{asset_path:path}", include_in_schema=False)
def web_asset(asset_path: str):
    candidate = (WEB / asset_path).resolve()
    if WEB.resolve() not in candidate.parents or not candidate.is_file():
        raise HTTPException(status_code=404, detail="No se encontró el recurso.")
    return FileResponse(candidate)
