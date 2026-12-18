from __future__ import annotations

import asyncio
import hmac
import ipaddress
import logging
import os
import threading
import time
import uuid
from collections import defaultdict, deque
from datetime import datetime, timezone
from typing import Deque, Dict, Optional, Tuple

from fastapi import APIRouter, Depends, HTTPException, Query, Request, status
from fastapi.security import OAuth2PasswordBearer
from google.auth.transport import requests
from google.oauth2 import id_token
from pydantic import BaseModel, EmailStr, Field
from sqlalchemy import delete as sql_delete, func, select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from backend.config import OmnisSettings, is_production_env
from backend.database import DatabaseUnavailableError, get_db, is_mock_session, set_pg_rls_context
from backend.models import (
    AuditLog,
    Conversation,
    GoalRecord,
    Message,
    RagFragmentRecord,
    RagMemory64D,
    TensorState8D,
    User,
    UserProfile,
    ZkAuditLedgerEntry,
)
from backend.schemas import (
    GoogleAuthRequest,
    Token,
    UserCreate,
    UserLogin,
    UserProfileResponse,
    UserProfileUpdate,
)
from backend.security import (
    create_access_token,
    decode_access_token,
    get_password_hash,
    verify_password,
)
from backend.security.env_secrets import get_secret
from backend.security.in_memory_store import fs_delete_doc, fs_find_one, fs_get_doc, fs_list_collection, fs_set_doc

logger = logging.getLogger("omnis.auth")

router = APIRouter(prefix="/api/auth", tags=["Authentication"])
user_router = APIRouter(prefix="/api/user", tags=["User Profile"])

oauth2_scheme = OAuth2PasswordBearer(tokenUrl="/api/auth/login")

MIN_PASSWORD_LENGTH = 12
GOOGLE_CLIENT_ID = (get_secret("GOOGLE_CLIENT_ID") or "").strip() or None

_bootstrap_lock = asyncio.Lock()
_bootstrap_completed_in_memory = False

_AUTH_RATE_WINDOW_SECONDS = 60.0
_AUTH_RATE_MAX_ATTEMPTS = 15
_AUTH_BACKOFF_BASE_SECONDS = 2.0
_AUTH_BACKOFF_MAX_SECONDS = 300.0
_AUTH_BACKOFF_THRESHOLD = 4
_auth_rate_lock = threading.Lock()
_auth_rate_buckets: Dict[Tuple[str, str], Deque[float]] = defaultdict(deque)
# Maps (endpoint, client_ip, identifier) -> (consecutive_failures, locked_until_monotonic)
_auth_failure_backoff: Dict[Tuple[str, str, str], Tuple[int, float]] = {}


class AdminBootstrapRequest(BaseModel):
    username: str = Field(..., min_length=3, max_length=80)
    email: EmailStr
    password: str = Field(..., min_length=MIN_PASSWORD_LENGTH, max_length=128)
    bootstrap_token: str = Field(..., min_length=16, max_length=512)


def reset_bootstrap_state_for_tests() -> None:
    """Resetuje in-memory příznak jednorázového bootstrapu (pouze pro izolované testy)."""
    global _bootstrap_completed_in_memory
    _bootstrap_completed_in_memory = False


def reset_auth_rate_limiter_for_tests() -> None:
    """Vymaže interní okna auth rate-limiteru a backoff čítače (pouze pro izolované testy)."""
    with _auth_rate_lock:
        _auth_rate_buckets.clear()
        _auth_failure_backoff.clear()


def _is_trusted_proxy_ip(host: str) -> bool:
    try:
        addr = ipaddress.ip_address(host)
        return addr.is_loopback or addr.is_private
    except ValueError:
        return False


def _resolve_client_ip(request: Optional[Request]) -> str:
    """
    Čte reálnou klientskou IP výhradně přes důvěryhodnou proxy (Caddy).
    PROČ: První (levá) položka X-Forwarded-For je spoofovatelná útočníkem; čteme
    přepsané X-Real-IP nebo první nedůvěryhodný hop zprava.
    """
    if request is None:
        return "unknown"
    direct_host = (request.client.host if request.client and request.client.host else "unknown").strip()
    if _is_trusted_proxy_ip(direct_host):
        real_ip = (request.headers.get("x-real-ip") or "").strip()
        if real_ip:
            return real_ip[:64]
        forwarded = (request.headers.get("x-forwarded-for") or "").strip()
        if forwarded:
            hops = [h.strip() for h in forwarded.split(",") if h.strip()]
            for hop in reversed(hops):
                if not _is_trusted_proxy_ip(hop):
                    return hop[:64]
            if hops:
                return hops[-1][:64]
    return direct_host[:64]


def _enforce_auth_rate_limit(endpoint: str, request: Optional[Request], identifier: str = "") -> None:
    now = time.monotonic()
    cutoff = now - _AUTH_RATE_WINDOW_SECONDS
    client_ip = _resolve_client_ip(request)
    cleaned_id = (identifier or "").strip().lower()[:128]
    keys: list[Tuple[str, str]] = [(f"{endpoint}:ip", client_ip)]
    if cleaned_id:
        keys.append((f"{endpoint}:id", f"{client_ip}:{cleaned_id}"))

    with _auth_rate_lock:
        backoff_key = (endpoint, client_ip, cleaned_id)
        fails, locked_until = _auth_failure_backoff.get(backoff_key, (0, 0.0))
        if locked_until > now:
            retry_after = max(1, int(locked_until - now) + 1)
            raise HTTPException(
                status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                detail="Účet nebo adresa je dočasně omezena kvůli opakovaným neúspěšným pokusům.",
                headers={"Retry-After": str(retry_after)},
            )
        for bucket_key in keys:
            bucket = _auth_rate_buckets[bucket_key]
            while bucket and bucket[0] <= cutoff:
                bucket.popleft()
            if len(bucket) >= _AUTH_RATE_MAX_ATTEMPTS:
                retry_after = max(1, int(_AUTH_RATE_WINDOW_SECONDS - (now - bucket[0])) + 1)
                raise HTTPException(
                    status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                    detail="Příliš mnoho pokusů o autentizaci. Zkuste to znovu za chvíli.",
                    headers={"Retry-After": str(retry_after)},
                )
        for bucket_key in keys:
            _auth_rate_buckets[bucket_key].append(now)


def _record_auth_failure(endpoint: str, request: Optional[Request], identifier: str = "") -> None:
    client_ip = _resolve_client_ip(request)
    cleaned_id = (identifier or "").strip().lower()[:128]
    backoff_key = (endpoint, client_ip, cleaned_id)
    now = time.monotonic()
    with _auth_rate_lock:
        fails, _ = _auth_failure_backoff.get(backoff_key, (0, 0.0))
        fails += 1
        locked_until = 0.0
        if fails >= _AUTH_BACKOFF_THRESHOLD:
            delay = min(_AUTH_BACKOFF_MAX_SECONDS, _AUTH_BACKOFF_BASE_SECONDS * (2 ** (fails - _AUTH_BACKOFF_THRESHOLD)))
            locked_until = now + delay
        _auth_failure_backoff[backoff_key] = (fails, locked_until)


def _reset_auth_failure(endpoint: str, request: Optional[Request], identifier: str = "") -> None:
    client_ip = _resolve_client_ip(request)
    cleaned_id = (identifier or "").strip().lower()[:128]
    with _auth_rate_lock:
        _auth_failure_backoff.pop((endpoint, client_ip, cleaned_id), None)


def _fs_dict_to_user(data: dict) -> User:
    created_raw = data.get("created_at")
    created_dt = (
        datetime.fromisoformat(created_raw)
        if isinstance(created_raw, str)
        else (created_raw if isinstance(created_raw, datetime) else datetime.now(timezone.utc))
    )
    return User(
        id=str(data.get("id") or data.get("username") or uuid.uuid4()),
        username=str(data.get("username") or ""),
        email=str(data.get("email") or "").lower(),
        google_id=data.get("google_id"),
        hashed_password=data.get("hashed_password"),
        role=str(data.get("role") or "STANDARD_USER"),
        is_active=bool(data.get("is_active", True)),
        is_approved=bool(data.get("is_approved", False)),
        created_at=created_dt,
    )


def _fs_save_user(user: User) -> None:
    fs_set_doc(
        "users",
        str(user.id),
        {
            "id": str(user.id),
            "username": user.username,
            "email": (user.email or "").lower(),
            "google_id": user.google_id,
            "hashed_password": user.hashed_password,
            "role": user.role,
            "is_active": bool(user.is_active),
            "is_approved": bool(user.is_approved),
            "created_at": (user.created_at or datetime.now(timezone.utc)).isoformat(),
        },
        merge=True,
    )


def _verify_google_oauth_token(raw_token: str) -> dict:
    """Verify a Google OAuth2 ID token when GOOGLE_CLIENT_ID is configured."""
    transport_req = requests.Request()
    if GOOGLE_CLIENT_ID:
        return id_token.verify_oauth2_token(raw_token, transport_req, GOOGLE_CLIENT_ID)
    raise ValueError("GOOGLE_CLIENT_ID není nakonfigurováno.")


async def get_current_user(token: str = Depends(oauth2_scheme), db: AsyncSession = Depends(get_db)):
    payload = decode_access_token(token)
    if not payload:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid token")

    username: Optional[str] = payload.get("sub")
    if not username:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid token payload")

    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        fs_user = fs_find_one("users", username=username)
        user = _fs_dict_to_user(fs_user) if fs_user else None
    else:
        result = await db.execute(select(User).where(User.username == username))
        user = result.scalar_one_or_none()
    if not user:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="User not found")
    if not user.is_active:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Uživatelský účet byl deaktivován.")
    if not user.is_approved:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Váš účet čeká na schválení administrátorem.")
    return user


@router.post("/bootstrap-admin", response_model=Token, status_code=status.HTTP_201_CREATED)
async def bootstrap_first_admin(
    req: AdminBootstrapRequest,
    request: Request,
    db: AsyncSession = Depends(get_db),
):
    """
    [FIX-09] Jednorázový kryptografický bootstrap prvního účtu ADMIN_OPERATOR.
    Vyžaduje nakonfigurovaný ADMIN_BOOTSTRAP_TOKEN (min. 16 znaků) a volitelně BOOTSTRAP_ADMIN_EMAIL.
    Po aktivaci prvního účtu ADMIN_OPERATOR se endpoint trvale zneplatní (HTTP 409).
    """
    global _bootstrap_completed_in_memory

    _enforce_auth_rate_limit("bootstrap_admin", request, req.email)

    settings = OmnisSettings()
    expected_token = (settings.ADMIN_BOOTSTRAP_TOKEN or os.getenv("ADMIN_BOOTSTRAP_TOKEN", "")).strip()
    expected_email = (settings.BOOTSTRAP_ADMIN_EMAIL or os.getenv("BOOTSTRAP_ADMIN_EMAIL", "")).strip().lower()

    if len(expected_token) < 16:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Admin bootstrap není aktivován (chybí platný ADMIN_BOOTSTRAP_TOKEN).",
        )

    if not hmac.compare_digest(req.bootstrap_token.strip().encode("utf-8"), expected_token.encode("utf-8")):
        _record_auth_failure("bootstrap_admin", request, req.email)
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Neplatný jednorázový bootstrap token.",
        )

    clean_email = req.email.strip().lower()
    if expected_email and not hmac.compare_digest(clean_email.encode("utf-8"), expected_email.encode("utf-8")):
        _record_auth_failure("bootstrap_admin", request, clean_email)
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="E-mail neodpovídá nakonfigurovanému BOOTSTRAP_ADMIN_EMAIL.",
        )

    clean_username = req.username.strip()
    if len(clean_username) < 3:
        raise HTTPException(status_code=400, detail="Uživatelské jméno musí mít alespoň 3 znaky.")
    if len(req.password) < MIN_PASSWORD_LENGTH:
        raise HTTPException(
            status_code=400,
            detail=f"Heslo administrátora musí mít alespoň {MIN_PASSWORD_LENGTH} znaků.",
        )

    async with _bootstrap_lock:
        if _bootstrap_completed_in_memory:
            raise HTTPException(
                status_code=status.HTTP_409_CONFLICT,
                detail="Admin bootstrap byl již dokončen a je trvale uzamčen.",
            )

        hashed_pw = get_password_hash(req.password)

        if is_mock_session(db):
            if is_production_env():
                raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
            existing_users = fs_list_collection("users")
            if any(str(u.get("role", "")).upper() == "ADMIN_OPERATOR" for u in existing_users):
                _bootstrap_completed_in_memory = True
                raise HTTPException(
                    status_code=status.HTTP_409_CONFLICT,
                    detail="Účet ADMIN_OPERATOR již existuje; bootstrap je trvale uzamčen.",
                )
            if any(
                str(u.get("username", "")).lower() == clean_username.lower()
                or str(u.get("email", "")).lower() == clean_email
                for u in existing_users
            ):
                raise HTTPException(status_code=400, detail="Uživatelské jméno nebo e-mail je již registrován.")

            uid = str(uuid.uuid4())
            admin_user = User(
                id=uid,
                username=clean_username,
                email=clean_email,
                hashed_password=hashed_pw,
                role="ADMIN_OPERATOR",
                is_active=True,
                is_approved=True,
                created_at=datetime.now(timezone.utc),
            )
            _fs_save_user(admin_user)
            fs_set_doc("user_profiles", uid, {"id": str(uuid.uuid4()), "user_id": uid, "preferences_json": {}}, merge=True)
            _bootstrap_completed_in_memory = True
        else:
            existing_admin = await db.execute(
                select(User.id).where(User.role == "ADMIN_OPERATOR").limit(1)
            )
            if existing_admin.scalar_one_or_none() is not None:
                _bootstrap_completed_in_memory = True
                raise HTTPException(
                    status_code=status.HTTP_409_CONFLICT,
                    detail="Účet ADMIN_OPERATOR již existuje; bootstrap je trvale uzamčen.",
                )

            dup = await db.execute(
                select(User).where(
                    (func.lower(User.username) == clean_username.lower()) | (func.lower(User.email) == clean_email)
                )
            )
            if dup.scalar_one_or_none() is not None:
                raise HTTPException(status_code=400, detail="Uživatelské jméno nebo e-mail je již registrován.")

            admin_user = User(
                username=clean_username,
                email=clean_email,
                hashed_password=hashed_pw,
                role="ADMIN_OPERATOR",
                is_active=True,
                is_approved=True,
            )
            db.add(admin_user)
            await db.flush()
            db.add(UserProfile(user_id=admin_user.id))
            db.add(
                AuditLog(
                    actor_email=clean_email,
                    target_email=clean_email,
                    action="ADMIN_BOOTSTRAP_COMPLETED",
                    details={"username": clean_username},
                )
            )
            try:
                await db.commit()
                await db.refresh(admin_user)
            except IntegrityError:
                await db.rollback()
                raise HTTPException(
                    status_code=status.HTTP_409_CONFLICT,
                    detail="Konflikt integrity při vytváření účtu administrátora.",
                )
            except Exception:
                await db.rollback()
                raise
            _bootstrap_completed_in_memory = True

        _reset_auth_failure("bootstrap_admin", request, clean_email)
        logger.info("One-time ADMIN_OPERATOR bootstrap completed (user_id=%s); bootstrap permanently locked.", admin_user.id)
        access_token = create_access_token(
            data={"sub": admin_user.username, "role": admin_user.role, "email": admin_user.email}
        )
        return {
            "access_token": access_token,
            "token_type": "bearer",
            "username": admin_user.username,
            "role": admin_user.role,
        }


@router.post("/register")
async def register(user_in: UserCreate, request: Request, db: AsyncSession = Depends(get_db)):
    clean_username = user_in.username.strip()
    clean_email = user_in.email.strip().lower()
    _enforce_auth_rate_limit("register", request, clean_email)
    if len(clean_username) < 3:
        raise HTTPException(status_code=400, detail="Uživatelské jméno musí mít alespoň 3 znaky.")
    if len(user_in.password) < MIN_PASSWORD_LENGTH:
        raise HTTPException(
            status_code=400,
            detail=f"Heslo musí mít alespoň {MIN_PASSWORD_LENGTH} znaků.",
        )

    hashed_pw = get_password_hash(user_in.password)

    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        existing_all = fs_list_collection("users")
        if any(
            str(u.get("username", "")).lower() == clean_username.lower()
            or str(u.get("email", "")).lower() == clean_email
            for u in existing_all
        ):
            raise HTTPException(status_code=400, detail="Uživatelské jméno nebo e-mail je již registrován.")
        uid = str(uuid.uuid4())
        now_utc = datetime.now(timezone.utc)
        user = User(
            id=uid,
            username=clean_username,
            email=clean_email,
            hashed_password=hashed_pw,
            role="STANDARD_USER",
            is_active=True,
            is_approved=False,
            created_at=now_utc,
        )
        _fs_save_user(user)
        fs_set_doc("user_profiles", uid, {"id": str(uuid.uuid4()), "user_id": uid, "preferences_json": {}}, merge=True)
    else:
        result = await db.execute(
            select(User).where(
                (func.lower(User.username) == clean_username.lower()) | (func.lower(User.email) == clean_email)
            )
        )
        if result.scalar_one_or_none():
            raise HTTPException(status_code=400, detail="Uživatelské jméno nebo e-mail je již registrován.")

        user = User(
            username=clean_username,
            email=clean_email,
            hashed_password=hashed_pw,
            role="STANDARD_USER",
            is_active=True,
            is_approved=False,
        )
        db.add(user)
        await db.flush()

        profile = UserProfile(user_id=user.id)
        db.add(profile)

        try:
            await db.commit()
            await db.refresh(user)
        except IntegrityError:
            await db.rollback()
            raise HTTPException(status_code=400, detail="Uživatelské jméno nebo e-mail je již registrován.")
        except Exception:
            await db.rollback()
            raise

    return {
        "access_token": "",
        "token_type": "bearer",
        "username": user.username,
        "role": user.role,
        "status": "pending",
        "message": "Registrace byla úspěšně odeslána a čeká na schválení administrátorem.",
    }


@router.post("/login", response_model=Token)
async def login(user_in: UserLogin, request: Request, db: AsyncSession = Depends(get_db)):
    identifier = user_in.username.strip()
    _enforce_auth_rate_limit("login", request, identifier)
    if not identifier or not user_in.password:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Jméno a heslo nesmí být prázdné.")

    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        users = fs_list_collection("users")
        matched = next(
            (
                u
                for u in users
                if u.get("username") == identifier or str(u.get("email", "")).lower() == identifier.lower()
            ),
            None,
        )
        user = _fs_dict_to_user(matched) if matched else None
    else:
        result = await db.execute(
            select(User).where(
                (User.username == identifier) | (func.lower(User.email) == identifier.lower())
            )
        )
        user = result.scalar_one_or_none()

    if not user or not user.hashed_password or not verify_password(user_in.password, user.hashed_password):
        _record_auth_failure("login", request, identifier)
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Nesprávné uživatelské jméno nebo heslo.")

    if not user.is_active:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Uživatelský účet byl deaktivován.")

    if not user.is_approved:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Váš účet čeká na schválení administrátorem.")

    _reset_auth_failure("login", request, identifier)
    access_token = create_access_token(data={"sub": user.username, "role": user.role})
    return {"access_token": access_token, "token_type": "bearer", "username": user.username, "role": user.role}


@router.post("/google", response_model=Token)
async def google_auth(req: GoogleAuthRequest, request: Request, db: AsyncSession = Depends(get_db)):
    _enforce_auth_rate_limit("google_auth", request)
    try:
        idinfo = _verify_google_oauth_token(req.id_token)

        raw_email = idinfo.get("email")
        if not raw_email:
            raise HTTPException(status_code=400, detail="Google token neobsahuje e-mailovou adresu.")
        email = raw_email.strip().lower()
        email_verified = bool(idinfo.get("email_verified", False))
        if not email_verified:
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="E-mail u Google účtu není ověřen.")

        google_id = idinfo["sub"]
        base_name = (idinfo.get("name") or email.split("@")[0]).strip()[:80] or email.split("@")[0]
        picture = idinfo.get("picture")

        if is_mock_session(db):
            if is_production_env():
                raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
            users = fs_list_collection("users")
            matched = next((u for u in users if u.get("google_id") == google_id), None)
            if not matched:
                matched = next((u for u in users if str(u.get("email", "")).lower() == email), None)
            if matched:
                user = _fs_dict_to_user(matched)
                needs_commit = False
                if not user.google_id:
                    user.google_id = google_id
                    needs_commit = True
            else:
                candidate_username = base_name
                if any(str(u.get("username", "")).lower() == candidate_username.lower() for u in users):
                    candidate_username = f"{base_name[:70]}_{uuid.uuid4().hex[:6]}"
                uid = str(uuid.uuid4())
                user = User(
                    id=uid,
                    username=candidate_username,
                    email=email,
                    google_id=google_id,
                    role="STANDARD_USER",
                    is_active=True,
                    is_approved=False,
                    created_at=datetime.now(timezone.utc),
                )
                fs_set_doc(
                    "user_profiles",
                    uid,
                    {"id": str(uuid.uuid4()), "user_id": uid, "avatar_url": picture, "preferences_json": {}},
                    merge=True,
                )
                needs_commit = True

            if needs_commit:
                _fs_save_user(user)
        else:
            result = await db.execute(select(User).where(User.google_id == google_id))
            user = result.scalar_one_or_none()
            needs_commit = False

            if not user:
                result = await db.execute(select(User).where(func.lower(User.email) == email))
                user = result.scalar_one_or_none()

                if user:
                    user.google_id = google_id
                    needs_commit = True
                else:
                    candidate_username = base_name
                    existing_name = await db.execute(
                        select(User).where(func.lower(User.username) == candidate_username.lower())
                    )
                    if existing_name.scalar_one_or_none():
                        candidate_username = f"{base_name[:70]}_{uuid.uuid4().hex[:6]}"

                    user = User(
                        username=candidate_username,
                        email=email,
                        google_id=google_id,
                        role="STANDARD_USER",
                        is_active=True,
                        is_approved=False,
                    )
                    db.add(user)
                    await db.flush()
                    profile = UserProfile(user_id=user.id, avatar_url=picture)
                    db.add(profile)
                    needs_commit = True

            if needs_commit:
                try:
                    await db.commit()
                    await db.refresh(user)
                except IntegrityError:
                    await db.rollback()
                    raise HTTPException(status_code=400, detail="Konflikt účtu při Google přihlášení.")
                except Exception:
                    await db.rollback()
                    raise

        if not user.is_active:
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Uživatelský účet byl deaktivován.")

        if not user.is_approved:
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Váš účet čeká na schválení administrátorem.")

        access_token = create_access_token(data={"sub": user.username, "role": user.role, "email": user.email})
        return {"access_token": access_token, "token_type": "bearer", "username": user.username, "role": user.role}
    except ValueError:
        raise HTTPException(status_code=400, detail="Invalid Google ID token")


@user_router.get("/profile", response_model=UserProfileResponse)
async def get_profile(current_user: User = Depends(get_current_user), db: AsyncSession = Depends(get_db)):
    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        profile_doc = fs_get_doc("user_profiles", str(current_user.id)) or {}
        if not profile_doc:
            profile_doc = {"id": str(uuid.uuid4()), "user_id": str(current_user.id), "preferences_json": {}}
            fs_set_doc("user_profiles", str(current_user.id), profile_doc, merge=True)
        return {
            "id": str(profile_doc.get("id") or current_user.id),
            "user_id": current_user.id,
            "username": current_user.username,
            "email": current_user.email,
            "avatar_url": profile_doc.get("avatar_url"),
            "birth_date": profile_doc.get("birth_date"),
            "bio": profile_doc.get("bio"),
            "preferences_json": profile_doc.get("preferences_json") or {},
            "role": current_user.role,
            "created_at": current_user.created_at,
        }

    await set_pg_rls_context(db, str(current_user.id), current_user.role)
    result = await db.execute(select(UserProfile).where(UserProfile.user_id == current_user.id))
    profile = result.scalar_one_or_none()
    if profile is None:
        profile = UserProfile(user_id=current_user.id)
        db.add(profile)
        try:
            await db.commit()
            await db.refresh(profile)
        except Exception:
            await db.rollback()
            raise

    return {
        "id": profile.id,
        "user_id": current_user.id,
        "username": current_user.username,
        "email": current_user.email,
        "avatar_url": profile.avatar_url,
        "birth_date": profile.birth_date,
        "bio": profile.bio,
        "preferences_json": profile.preferences_json or {},
        "role": current_user.role,
        "created_at": current_user.created_at,
    }


@user_router.put("/profile", response_model=UserProfileResponse)
async def update_profile(
    profile_in: UserProfileUpdate,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
):
    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        profile_doc = fs_get_doc("user_profiles", str(current_user.id)) or {
            "id": str(uuid.uuid4()),
            "user_id": str(current_user.id),
            "preferences_json": {},
        }
        if profile_in.avatar_url is not None:
            profile_doc["avatar_url"] = profile_in.avatar_url
        if profile_in.birth_date is not None:
            profile_doc["birth_date"] = profile_in.birth_date.isoformat() if hasattr(profile_in.birth_date, "isoformat") else profile_in.birth_date
        if profile_in.bio is not None:
            profile_doc["bio"] = profile_in.bio
        if profile_in.preferences_json is not None:
            profile_doc["preferences_json"] = profile_in.preferences_json
        fs_set_doc("user_profiles", str(current_user.id), profile_doc, merge=True)
        return await get_profile(current_user, db)

    await set_pg_rls_context(db, str(current_user.id), current_user.role)
    result = await db.execute(select(UserProfile).where(UserProfile.user_id == current_user.id))
    profile = result.scalar_one_or_none()
    if profile is None:
        profile = UserProfile(user_id=current_user.id)
        db.add(profile)

    if profile_in.avatar_url is not None:
        profile.avatar_url = profile_in.avatar_url
    if profile_in.birth_date is not None:
        profile.birth_date = profile_in.birth_date
    if profile_in.bio is not None:
        profile.bio = profile_in.bio
    if profile_in.preferences_json is not None:
        profile.preferences_json = profile_in.preferences_json

    try:
        await db.commit()
    except Exception:
        await db.rollback()
        raise

    return await get_profile(current_user, db)


@user_router.get("/export")
async def export_user_data_gdpr(
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
):
    """
    [GDPR čl. 15] Export osobních dat přihlášeného uživatele ve strukturovaném JSON.
    Nikdy nevrací hashed_password, tajemství ze secret_vault ani data jiných uživatelů.
    """
    uid = str(current_user.id)
    exported_at = datetime.now(timezone.utc).isoformat()
    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        profile_doc = fs_get_doc("user_profiles", uid) or {}
        sessions = fs_list_collection("omnis_sessions", filters={"user_id": uid})
        return {
            "gdpr_article": "15",
            "exported_at_utc": exported_at,
            "user": {
                "id": uid,
                "username": current_user.username,
                "email": current_user.email,
                "role": current_user.role,
                "created_at": current_user.created_at.isoformat() if current_user.created_at else None,
            },
            "profile": {
                "avatar_url": profile_doc.get("avatar_url"),
                "birth_date": profile_doc.get("birth_date"),
                "bio": profile_doc.get("bio"),
                "preferences_json": profile_doc.get("preferences_json") or {},
            },
            "conversations": sessions,
            "messages": [],
            "goals": [],
            "rag_fragments": [],
            "rag_memory_64d": [],
            "tensor_states_8d": [],
            "audit_ledger_commitments": [],
        }

    await set_pg_rls_context(db, uid, current_user.role)
    profile_row = (await db.execute(select(UserProfile).where(UserProfile.user_id == uid))).scalar_one_or_none()
    convs = (await db.execute(select(Conversation).where(Conversation.user_id == uid))).scalars().all()
    msgs = (await db.execute(select(Message).where(Message.user_id == uid))).scalars().all()
    goals = (await db.execute(select(GoalRecord).where(GoalRecord.user_id == uid))).scalars().all()
    frags = (await db.execute(select(RagFragmentRecord).where(RagFragmentRecord.user_id == uid))).scalars().all()
    rag64 = (await db.execute(select(RagMemory64D).where(RagMemory64D.user_id == uid))).scalars().all()
    tensors = (await db.execute(select(TensorState8D).where(TensorState8D.user_id == uid))).scalars().all()
    ledger_rows = (
        await db.execute(select(ZkAuditLedgerEntry).where(ZkAuditLedgerEntry.user_id == uid))
    ).scalars().all()

    return {
        "gdpr_article": "15",
        "exported_at_utc": exported_at,
        "user": {
            "id": uid,
            "username": current_user.username,
            "email": current_user.email,
            "role": current_user.role,
            "created_at": current_user.created_at.isoformat() if current_user.created_at else None,
        },
        "profile": {
            "avatar_url": profile_row.avatar_url if profile_row else None,
            "birth_date": profile_row.birth_date.isoformat() if (profile_row and profile_row.birth_date) else None,
            "bio": profile_row.bio if profile_row else None,
            "preferences_json": (profile_row.preferences_json or {}) if profile_row else {},
        },
        "conversations": [
            {
                "id": str(c.id),
                "title": c.title,
                "ontology_domain": c.ontology_domain,
                "created_at": c.created_at.isoformat() if c.created_at else None,
            }
            for c in convs
        ],
        "messages": [
            {
                "id": str(m.id),
                "thread_id": m.thread_id,
                "role": m.role,
                "content": m.content,
                "created_at": m.created_at.isoformat() if m.created_at else None,
            }
            for m in msgs
        ],
        "goals": [
            {"id": str(g.id), "title": g.title, "description": g.description, "status": g.status}
            for g in goals
        ],
        "rag_fragments": [
            {"id": str(f.id), "thread_id": f.thread_id, "title": f.title, "summary": f.summary}
            for f in frags
        ],
        "rag_memory_64d": [
            {"id": str(r.id), "thread_id": r.thread_id, "domain": r.domain, "content": r.content}
            for r in rag64
        ],
        "tensor_states_8d": [
            {"id": str(t.id), "session_id": t.session_id, "priority_profile": t.priority_profile, "state_hash": t.state_hash}
            for t in tensors
        ],
        "audit_ledger_commitments": [
            {
                "seq_id": int(a.seq_id),
                "tier": str(a.tier),
                "query_hash": str(a.query_hash),
                "commitment_hash": str(a.commitment_hash),
                "created_at": a.created_at.isoformat() if a.created_at else None,
            }
            for a in ledger_rows
        ],
    }


@user_router.delete("/account")
async def delete_user_account_gdpr(
    confirm: bool = Query(False, description="Musí být true pro trvalé smazání účtu."),
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
):
    """
    [GDPR čl. 17 & Google Play Account Deletion] Trvalé smazání uživatelského účtu a osobních dat.
    PROČ: Neměnný append-only řetězec public.zk_audit_ledger se NIKDY nemaže ani nemění —
    obsahuje pouze UUID/hash závazky bez surového e-mailu a obsahu dotazu.
    """
    if not confirm:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Pro trvalé smazání účtu je vyžadován parametr confirm=true.",
        )

    uid = str(current_user.id)
    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        for doc in fs_list_collection("omnis_sessions", filters={"user_id": uid}):
            doc_id = str(doc.get("id") or doc.get("sessionId") or "")
            if doc_id:
                fs_delete_doc("omnis_sessions", doc_id)
        fs_delete_doc("user_profiles", uid)
        fs_delete_doc("users", uid)
        return {
            "status": "deleted",
            "gdpr_article": "17",
            "ledger_chain_preserved": True,
            "message": "Účet a všechna uživatelská data byla trvale smazána.",
        }

    await set_pg_rls_context(db, uid, current_user.role)
    try:
        await db.execute(sql_delete(RagMemory64D).where(RagMemory64D.user_id == uid))
        await db.execute(sql_delete(TensorState8D).where(TensorState8D.user_id == uid))
        await db.execute(sql_delete(RagFragmentRecord).where(RagFragmentRecord.user_id == uid))
        await db.execute(sql_delete(GoalRecord).where(GoalRecord.user_id == uid))
        await db.execute(sql_delete(Message).where(Message.user_id == uid))
        await db.execute(sql_delete(Conversation).where(Conversation.user_id == uid))
        await db.execute(sql_delete(UserProfile).where(UserProfile.user_id == uid))
        await db.execute(sql_delete(User).where(User.id == uid))
        await db.commit()
    except Exception:
        await db.rollback()
        raise

    return {
        "status": "deleted",
        "gdpr_article": "17",
        "ledger_chain_preserved": True,
        "message": "Účet a všechna uživatelská data byla trvale smazána (zk_audit_ledger hash řetězec zachován).",
    }
