import os
import re
import hmac
import sqlite3
import hashlib
import secrets
from datetime import datetime, timedelta, timezone
from pathlib import Path

import jwt
from fastapi import FastAPI, HTTPException, Depends
from fastapi.security import HTTPBearer, HTTPAuthorizationCredentials
from pydantic import BaseModel, Field

BASE_DIR = Path(__file__).resolve().parent
DATA_DIR = BASE_DIR / "data"
DB_PATH = DATA_DIR / "users.db"

SECRET_KEY = os.getenv("AS_YOU_WISH_SECRET")
if not SECRET_KEY:
    raise RuntimeError("AS_YOU_WISH_SECRET environment variable is required")

ALGORITHM = "HS256"
TOKEN_MINUTES = 30

app = FastAPI(
    title="AS YOU WISH API",
    version="1.0.0",
    description="ETERNAL-REMOTE Authentication API"
)

security = HTTPBearer()


def get_db():
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(DB_PATH)
    conn.row_factory = sqlite3.Row
    return conn


def init_db():
    with get_db() as conn:
        conn.execute("""
            CREATE TABLE IF NOT EXISTS users (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                username TEXT NOT NULL UNIQUE COLLATE NOCASE,
                password_hash TEXT NOT NULL,
                password_salt TEXT NOT NULL,
                created_at TEXT NOT NULL
            )
        """)


init_db()


class RegisterRequest(BaseModel):
    username: str = Field(min_length=3, max_length=32)
    password: str = Field(min_length=8, max_length=128)


class LoginRequest(BaseModel):
    username: str = Field(min_length=3, max_length=32)
    password: str = Field(min_length=8, max_length=128)


def validate_username(username: str):
    if not re.fullmatch(r"[A-Za-z0-9_]+", username):
        raise HTTPException(
            status_code=400,
            detail="Username may contain only letters, numbers and underscore"
        )


def hash_password(password: str, salt: bytes) -> str:
    result = hashlib.scrypt(
        password.encode("utf-8"),
        salt=salt,
        n=2**14,
        r=8,
        p=1,
        dklen=64
    )
    return result.hex()


def create_token(user_id: int, username: str) -> str:
    now = datetime.now(timezone.utc)
    payload = {
        "sub": str(user_id),
        "username": username,
        "iat": now,
        "exp": now + timedelta(minutes=TOKEN_MINUTES)
    }
    return jwt.encode(payload, SECRET_KEY, algorithm=ALGORITHM)


def current_user(
    credentials: HTTPAuthorizationCredentials = Depends(security)
):
    token = credentials.credentials

    try:
        payload = jwt.decode(
            token,
            SECRET_KEY,
            algorithms=[ALGORITHM]
        )
        user_id = int(payload["sub"])
    except (jwt.InvalidTokenError, KeyError, ValueError):
        raise HTTPException(status_code=401, detail="Invalid or expired token")

    with get_db() as conn:
        user = conn.execute(
            "SELECT id, username, created_at FROM users WHERE id = ?",
            (user_id,)
        ).fetchone()

    if user is None:
        raise HTTPException(status_code=401, detail="Account not found")

    return dict(user)


@app.get("/")
def home():
    return {
        "app": "AS YOU WISH",
        "project": "ETERNAL-REMOTE",
        "status": "running"
    }


@app.get("/health")
def health():
    return {
        "status": "healthy",
        "service": "AS YOU WISH API"
    }


@app.post("/auth/register", status_code=201)
def register(data: RegisterRequest):
    username = data.username.strip()
    validate_username(username)

    salt = secrets.token_bytes(16)
    password_hash = hash_password(data.password, salt)
    created_at = datetime.now(timezone.utc).isoformat()

    try:
        with get_db() as conn:
            cursor = conn.execute(
                """
                INSERT INTO users
                (username, password_hash, password_salt, created_at)
                VALUES (?, ?, ?, ?)
                """,
                (username, password_hash, salt.hex(), created_at)
            )
            user_id = cursor.lastrowid
    except sqlite3.IntegrityError:
        raise HTTPException(status_code=409, detail="Username already exists")

    return {
        "message": "Account created successfully",
        "user": {
            "id": user_id,
            "username": username
        }
    }


@app.post("/auth/login")
def login(data: LoginRequest):
    username = data.username.strip()

    with get_db() as conn:
        user = conn.execute(
            "SELECT * FROM users WHERE username = ? COLLATE NOCASE",
            (username,)
        ).fetchone()

    if user is None:
        raise HTTPException(status_code=401, detail="Invalid username or password")

    salt = bytes.fromhex(user["password_salt"])
    submitted_hash = hash_password(data.password, salt)

    if not hmac.compare_digest(submitted_hash, user["password_hash"]):
        raise HTTPException(status_code=401, detail="Invalid username or password")

    token = create_token(user["id"], user["username"])

    return {
        "access_token": token,
        "token_type": "bearer",
        "expires_in": TOKEN_MINUTES * 60,
        "user": {
            "id": user["id"],
            "username": user["username"]
        }
    }


@app.get("/auth/me")
def me(user: dict = Depends(current_user)):
    return {
        "user": user
    }
