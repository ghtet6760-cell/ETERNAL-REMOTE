import os
import re
import hmac
import sqlite3
import hashlib
import secrets
import json
import urllib.request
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


MYANMAR_BOUNDARY_URL = (
    "https://www.geoboundaries.org/data/snapshots/"
    "1c423398df24ddf6e730b116567d2181c9782778d0459c3f3b76ca2f9f12b6bc/"
    "gbOpen/MMR/ADM0/geoBoundaries-MMR-ADM0_simplified.geojson"
)
MYANMAR_BOUNDARY_PATH = DATA_DIR / "myanmar-boundary.geojson"


def load_myanmar_geometry():
    """Load a verified geoBoundaries MMR ADM0 polygon; fail closed if unavailable."""
    try:
        if not MYANMAR_BOUNDARY_PATH.exists():
            request = urllib.request.Request(
                MYANMAR_BOUNDARY_URL,
                headers={"User-Agent": "AS-YOU-WISH/1.0"}
            )
            with urllib.request.urlopen(request, timeout=8) as response:
                raw = response.read(8_000_000)
            document = json.loads(raw.decode("utf-8"))
            features = document.get("features", [])
            if not features or len(features) != 1:
                raise ValueError("Unexpected Myanmar boundary feature count")
            properties = features[0].get("properties") or {}
            if properties.get("shapeGroup") != "MMR":
                raise ValueError("Boundary ISO code is not MMR")
            geometry = features[0].get("geometry") or {}
            if geometry.get("type") not in ("Polygon", "MultiPolygon"):
                raise ValueError("Unsupported Myanmar boundary geometry")
            DATA_DIR.mkdir(parents=True, exist_ok=True)
            temp_path = MYANMAR_BOUNDARY_PATH.with_suffix(".tmp")
            temp_path.write_text(json.dumps(document), encoding="utf-8")
            temp_path.replace(MYANMAR_BOUNDARY_PATH)
        document = json.loads(MYANMAR_BOUNDARY_PATH.read_text(encoding="utf-8"))
        features = document.get("features", [])
        if len(features) != 1:
            raise ValueError("Invalid cached Myanmar boundary")
        feature = features[0]
        if (feature.get("properties") or {}).get("shapeGroup") != "MMR":
            raise ValueError("Cached boundary is not Myanmar")
        geometry = feature.get("geometry") or {}
        if geometry.get("type") not in ("Polygon", "MultiPolygon"):
            raise ValueError("Invalid cached boundary geometry")
        return geometry
    except Exception as error:
        raise HTTPException(
            status_code=503,
            detail="Myanmar boundary verification is temporarily unavailable; location sharing is disabled"
        ) from error


def point_in_ring(longitude: float, latitude: float, ring: list) -> bool:
    inside = False
    if len(ring) < 4:
        return False
    j = len(ring) - 1
    for i in range(len(ring)):
        xi, yi = float(ring[i][0]), float(ring[i][1])
        xj, yj = float(ring[j][0]), float(ring[j][1])
        cross = (longitude - xi) * (yj - yi) - (latitude - yi) * (xj - xi)
        if abs(cross) < 1e-10 and min(xi, xj) - 1e-10 <= longitude <= max(xi, xj) + 1e-10 and min(yi, yj) - 1e-10 <= latitude <= max(yi, yj) + 1e-10:
            return True
        if (yi > latitude) != (yj > latitude):
            intersection = (xj - xi) * (latitude - yi) / ((yj - yi) or 1e-30) + xi
            if longitude < intersection:
                inside = not inside
        j = i
    return inside


def point_in_polygon(longitude: float, latitude: float, polygon: list) -> bool:
    if not polygon or not point_in_ring(longitude, latitude, polygon[0]):
        return False
    return not any(point_in_ring(longitude, latitude, hole) for hole in polygon[1:])


def is_inside_myanmar(longitude: float, latitude: float) -> bool:
    geometry = load_myanmar_geometry()
    if geometry["type"] == "Polygon":
        polygons = [geometry["coordinates"]]
    else:
        polygons = geometry["coordinates"]
    return any(point_in_polygon(longitude, latitude, polygon) for polygon in polygons)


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
        conn.execute("""
            CREATE TABLE IF NOT EXISTS pair_codes (
                code TEXT PRIMARY KEY,
                owner_id INTEGER NOT NULL,
                expires_at TEXT NOT NULL,
                used INTEGER NOT NULL DEFAULT 0
            )
        """)
        conn.execute("""
            CREATE TABLE IF NOT EXISTS device_pairs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_a INTEGER NOT NULL,
                user_b INTEGER NOT NULL,
                created_at TEXT NOT NULL,
                UNIQUE(user_a, user_b)
            )
        """)
        conn.execute("""
            CREATE TABLE IF NOT EXISTS shared_locations (
                pair_id INTEGER NOT NULL,
                user_id INTEGER NOT NULL,
                latitude REAL NOT NULL,
                longitude REAL NOT NULL,
                updated_at TEXT NOT NULL,
                PRIMARY KEY(pair_id, user_id)
            )
        """)
        conn.execute("""
            CREATE TABLE IF NOT EXISTS shared_photos (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                pair_id INTEGER NOT NULL,
                sender_id INTEGER NOT NULL,
                filename TEXT NOT NULL,
                mime_type TEXT NOT NULL,
                image_data BLOB NOT NULL,
                created_at TEXT NOT NULL
            )
        """)
        conn.execute("""
            CREATE TABLE IF NOT EXISTS call_signals (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                pair_id INTEGER NOT NULL,
                sender_id INTEGER NOT NULL,
                recipient_id INTEGER NOT NULL,
                kind TEXT NOT NULL,
                payload TEXT NOT NULL,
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


class PairJoinRequest(BaseModel):
    code: str = Field(min_length=6, max_length=6)


class LocationRequest(BaseModel):
    latitude: float = Field(ge=-90, le=90)
    longitude: float = Field(ge=-180, le=180)


class PhotoSendRequest(BaseModel):
    filename: str = Field(min_length=1, max_length=120)
    mime_type: str = Field(pattern="^image/(jpeg|png|webp|gif)$")
    image_base64: str = Field(min_length=1, max_length=7_000_000)


class CallSignalRequest(BaseModel):
    kind: str = Field(pattern="^(offer|answer|ice|hangup)$")
    payload: str = Field(min_length=1, max_length=12000)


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



def get_pair_for_user(conn, user_id: int):
    pair = conn.execute(
        "SELECT * FROM device_pairs WHERE user_a = ? OR user_b = ? LIMIT 1",
        (user_id, user_id)
    ).fetchone()
    if pair is None:
        raise HTTPException(status_code=404, detail="No paired device")
    return pair


@app.post("/pair/create")
def create_pair_code(user: dict = Depends(current_user)):
    code = f"{secrets.randbelow(900000) + 100000}"
    expires = (datetime.now(timezone.utc) + timedelta(minutes=10)).isoformat()
    with get_db() as conn:
        conn.execute(
            "DELETE FROM pair_codes WHERE expires_at < ? OR used = 1",
            (datetime.now(timezone.utc).isoformat(),)
        )
        conn.execute(
            "INSERT INTO pair_codes(code, owner_id, expires_at, used) VALUES(?, ?, ?, 0)",
            (code, user["id"], expires)
        )
    return {"pair_code": code, "expires_at": expires, "expires_in": 600}


@app.post("/pair/join")
def join_pair(data: PairJoinRequest, user: dict = Depends(current_user)):
    now = datetime.now(timezone.utc).isoformat()
    with get_db() as conn:
        invite = conn.execute(
            "SELECT * FROM pair_codes WHERE code = ? AND used = 0 AND expires_at > ?",
            (data.code, now)
        ).fetchone()
        if invite is None:
            raise HTTPException(status_code=400, detail="Invalid or expired pairing code")
        if invite["owner_id"] == user["id"]:
            raise HTTPException(status_code=400, detail="Cannot pair an account with itself")
        a, b = sorted((int(invite["owner_id"]), int(user["id"])))
        try:
            conn.execute(
                "INSERT INTO device_pairs(user_a, user_b, created_at) VALUES(?, ?, ?)",
                (a, b, now)
            )
        except sqlite3.IntegrityError:
            raise HTTPException(status_code=409, detail="These accounts are already paired")
        conn.execute("UPDATE pair_codes SET used = 1 WHERE code = ?", (data.code,))
    return {"message": "Devices paired", "paired": True}


@app.get("/pair/status")
def pair_status(user: dict = Depends(current_user)):
    with get_db() as conn:
        pair = conn.execute(
            "SELECT * FROM device_pairs WHERE user_a = ? OR user_b = ? LIMIT 1",
            (user["id"], user["id"])
        ).fetchone()
        if pair is None:
            return {"paired": False}
        other_id = pair["user_b"] if pair["user_a"] == user["id"] else pair["user_a"]
        other = conn.execute("SELECT username FROM users WHERE id = ?", (other_id,)).fetchone()
    return {"paired": True, "partner_username": other["username"] if other else "Unknown"}


@app.post("/location/share")
def share_location(data: LocationRequest, user: dict = Depends(current_user)):
    if not is_inside_myanmar(data.longitude, data.latitude):
        raise HTTPException(status_code=400, detail="Location sharing is available only inside Myanmar")
    now = datetime.now(timezone.utc).isoformat()
    with get_db() as conn:
        pair = get_pair_for_user(conn, user["id"])
        conn.execute(
            """INSERT INTO shared_locations(pair_id, user_id, latitude, longitude, updated_at)
               VALUES(?, ?, ?, ?, ?)
               ON CONFLICT(pair_id, user_id) DO UPDATE SET
               latitude=excluded.latitude, longitude=excluded.longitude, updated_at=excluded.updated_at""",
            (pair["id"], user["id"], data.latitude, data.longitude, now)
        )
    return {"shared": True, "updated_at": now}


@app.get("/location/latest")
def latest_location(user: dict = Depends(current_user)):
    with get_db() as conn:
        pair = get_pair_for_user(conn, user["id"])
        other_id = pair["user_b"] if pair["user_a"] == user["id"] else pair["user_a"]
        row = conn.execute(
            "SELECT latitude, longitude, updated_at FROM shared_locations WHERE pair_id = ? AND user_id = ?",
            (pair["id"], other_id)
        ).fetchone()
    if row is None:
        return {"available": False}
    try:
        updated_at = datetime.fromisoformat(row["updated_at"])
        if updated_at.tzinfo is None:
            updated_at = updated_at.replace(tzinfo=timezone.utc)
        if datetime.now(timezone.utc) - updated_at > timedelta(minutes=5):
            with get_db() as conn:
                conn.execute(
                    "DELETE FROM shared_locations WHERE pair_id = ? AND user_id = ?",
                    (pair["id"], other_id)
                )
            return {"available": False}
    except (TypeError, ValueError):
        return {"available": False}
    if not is_inside_myanmar(float(row["longitude"]), float(row["latitude"])):
        with get_db() as conn:
            conn.execute(
                "DELETE FROM shared_locations WHERE pair_id = ? AND user_id = ?",
                (pair["id"], other_id)
            )
        return {"available": False}
    return {"available": True, **dict(row)}


@app.delete("/location/share")
def stop_location_sharing(user: dict = Depends(current_user)):
    with get_db() as conn:
        pair = get_pair_for_user(conn, user["id"])
        conn.execute(
            "DELETE FROM shared_locations WHERE pair_id = ? AND user_id = ?",
            (pair["id"], user["id"])
        )
    return {"shared": False, "deleted": True}


@app.post("/photos/send")
def send_shared_photo(data: PhotoSendRequest, user: dict = Depends(current_user)):
    import base64
    import binascii

    try:
        image_data = base64.b64decode(data.image_base64, validate=True)
    except (binascii.Error, ValueError):
        raise HTTPException(status_code=400, detail="Invalid image data")
    if not image_data or len(image_data) > 5_000_000:
        raise HTTPException(status_code=413, detail="Image must be 5 MB or smaller")
    now = datetime.now(timezone.utc).isoformat()
    with get_db() as conn:
        pair = get_pair_for_user(conn, user["id"])
        count = conn.execute(
            "SELECT COUNT(*) FROM shared_photos WHERE pair_id = ?", (pair["id"],)
        ).fetchone()[0]
        if count >= 200:
            raise HTTPException(status_code=507, detail="Shared Gallery is full")
        cursor = conn.execute(
            """INSERT INTO shared_photos
               (pair_id, sender_id, filename, mime_type, image_data, created_at)
               VALUES (?, ?, ?, ?, ?, ?)""",
            (pair["id"], user["id"], data.filename, data.mime_type, image_data, now)
        )
        photo_id = cursor.lastrowid
    return {"sent": True, "photo_id": photo_id, "created_at": now}


@app.get("/photos/gallery")
def get_shared_gallery(user: dict = Depends(current_user)):
    import base64

    with get_db() as conn:
        pair = get_pair_for_user(conn, user["id"])
        rows = conn.execute(
            """SELECT p.id, p.sender_id, u.username AS sender_username,
                      p.filename, p.mime_type, p.image_data, p.created_at
               FROM shared_photos p
               JOIN users u ON u.id = p.sender_id
               WHERE p.pair_id = ?
               ORDER BY p.id DESC LIMIT 100""",
            (pair["id"],)
        ).fetchall()
    return {
        "photos": [
            {
                "id": row["id"],
                "sender_id": row["sender_id"],
                "sender_username": row["sender_username"],
                "filename": row["filename"],
                "mime_type": row["mime_type"],
                "image_base64": base64.b64encode(row["image_data"]).decode("ascii"),
                "created_at": row["created_at"],
            }
            for row in rows
        ]
    }


@app.get("/calls/ice-servers")
def get_call_ice_servers(user: dict = Depends(current_user)):
    """Return the configured Metered ICE server array only to an authenticated paired account."""
    with get_db() as conn:
        get_pair_for_user(conn, user["id"])

    raw_config = os.getenv("METERED_ICE_SERVERS_JSON", "").strip()
    if not raw_config:
        raise HTTPException(status_code=503, detail="TURN service is not configured")

    try:
        ice_servers = json.loads(raw_config)
        if not isinstance(ice_servers, list) or not ice_servers:
            raise ValueError("ICE server list must be a non-empty array")
        has_turn = False
        for item in ice_servers:
            if not isinstance(item, dict):
                raise ValueError("Invalid ICE server entry")
            urls = item.get("urls")
            url_list = urls if isinstance(urls, list) else [urls]
            if not url_list or not all(isinstance(url, str) and url for url in url_list):
                raise ValueError("Invalid ICE server URLs")
            if any(url.startswith(("turn:", "turns:")) for url in url_list):
                has_turn = True
            if any(url.startswith(("turn:", "turns:")) for url in url_list):
                if not item.get("username") or not item.get("credential"):
                    raise ValueError("TURN credentials are incomplete")
        if not has_turn:
            raise ValueError("At least one TURN URL is required")
    except (TypeError, ValueError, json.JSONDecodeError) as error:
        raise HTTPException(status_code=503, detail="TURN server configuration is invalid") from error

    return {"ice_servers": ice_servers}


@app.post("/calls/signal")
def send_call_signal(data: CallSignalRequest, user: dict = Depends(current_user)):
    now_dt = datetime.now(timezone.utc)
    now = now_dt.isoformat()
    cutoff = (now_dt - timedelta(minutes=2)).isoformat()
    rate_cutoff = (now_dt - timedelta(seconds=10)).isoformat()

    with get_db() as conn:
        pair = get_pair_for_user(conn, user["id"])
        recipient_id = pair["user_b"] if pair["user_a"] == user["id"] else pair["user_a"]

        # Signaling messages are short-lived; discard stale messages on every write.
        conn.execute("DELETE FROM call_signals WHERE created_at < ?", (cutoff,))

        sent_recently = conn.execute(
            """SELECT COUNT(*) FROM call_signals
               WHERE pair_id = ? AND sender_id = ? AND created_at >= ?""",
            (pair["id"], user["id"], rate_cutoff)
        ).fetchone()[0]
        if sent_recently >= 30:
            raise HTTPException(status_code=429, detail="Too many call signaling messages")

        queued = conn.execute(
            """SELECT COUNT(*) FROM call_signals
               WHERE pair_id = ? AND recipient_id = ?""",
            (pair["id"], recipient_id)
        ).fetchone()[0]
        if queued >= 100:
            raise HTTPException(status_code=429, detail="Call signaling queue is full")

        conn.execute(
            """INSERT INTO call_signals
               (pair_id, sender_id, recipient_id, kind, payload, created_at)
               VALUES (?, ?, ?, ?, ?, ?)""",
            (pair["id"], user["id"], recipient_id, data.kind, data.payload, now)
        )
    return {"queued": True, "kind": data.kind, "created_at": now}


@app.get("/calls/signals")
def receive_call_signals(user: dict = Depends(current_user)):
    now = datetime.now(timezone.utc)
    cutoff = (now - timedelta(minutes=2)).isoformat()
    with get_db() as conn:
        pair = get_pair_for_user(conn, user["id"])
        conn.execute("DELETE FROM call_signals WHERE created_at < ?", (cutoff,))
        rows = conn.execute(
            """SELECT id, kind, payload, created_at FROM call_signals
               WHERE pair_id = ? AND recipient_id = ?
               ORDER BY id ASC LIMIT 50""",
            (pair["id"], user["id"])
        ).fetchall()
        if rows:
            conn.executemany(
                "DELETE FROM call_signals WHERE id = ?",
                [(row["id"],) for row in rows]
            )
    return {"signals": [dict(row) for row in rows]}
