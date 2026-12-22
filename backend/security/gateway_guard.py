"""
O.M.N.I.S. Sovereign Gateway Verification Guard (backend/security/gateway_guard.py)
"""

from __future__ import annotations

import hashlib
import hmac
import logging
import os
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import AsyncGenerator, List, Optional

from fastapi import Depends, Header, HTTPException, status
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from backend.config import get_settings
from backend.models import User
from backend.security.auth_utils import decode_access_token
from backend.security.in_memory_store import fs_find_one

logger = logging.getLogger("omnis.security.gateway_guard")

_VAULT_SYNC_KEYS: List[str] = []


async def _get_db_dependency() -> AsyncGenerator[Optional[AsyncSession], None]:
    from backend.database import get_db

    async for session in get_db():
        yield session


def set_vault_sync_keys(keys: List[str]) -> None:
    """Aktualizuje aktivní synchronizační klíče načtené z šifrovaného serverového trezoru."""
    global _VAULT_SYNC_KEYS
    _VAULT_SYNC_KEYS = [k.strip() for k in keys if k and k.strip()]


@dataclass(frozen=True)
class AuthenticatedCaller:
    uid: str
    email: Optional[str]
    auth_method: str
    role: str = "STANDARD_USER"

    @property
    def is_admin(self) -> bool:
        return self.role == "ADMIN_OPERATOR"


def _candidate_service_keys() -> List[str]:
    settings = get_settings()
    candidates: List[str] = []
    for raw in (
        os.getenv("OMNIS_GATEWAY_TOKEN"),
        os.getenv("OMNIS_SYNC_API_KEY"),
        settings.OMNIS_SYNC_API_KEY,
        *_VAULT_SYNC_KEYS,
    ):
        cleaned = (raw or "").strip()
        if cleaned and cleaned not in candidates:
            candidates.append(cleaned)
    return candidates


def _matches_service_key(presented: Optional[str], candidates: List[str]) -> bool:
    if not presented:
        return False
    clean = presented.strip()
    if not clean:
        return False
    return any(hmac.compare_digest(clean, expected) for expected in candidates)


async def _resolve_active_db_user(
    username: str,
    db: Optional[AsyncSession],
) -> Optional[User]:
    from backend.database import is_mock_session

    if db is None or is_mock_session(db):
        doc = fs_find_one("users", username=username)
        if not doc:
            return None
        return User(
            id=str(doc.get("id") or doc.get("username")),
            username=str(doc.get("username") or username),
            email=str(doc.get("email") or ""),
            role=str(doc.get("role") or "STANDARD_USER"),
            is_active=bool(doc.get("is_active", True)),
            is_approved=bool(doc.get("is_approved", False)),
        )

    result = await db.execute(select(User).where(User.username == username))
    return result.scalar_one_or_none()


async def verify_omnis_auth(
    authorization: Optional[str] = Header(None),
    x_omnis_api_key: Optional[str] = Header(None, alias="X-OMNIS-API-KEY"),
    db: Optional[AsyncSession] = Depends(_get_db_dependency),
) -> AuthenticatedCaller:
    """
    Ověřuje volajícího pomocí X-OMNIS-API-KEY / Bearer service API key (server-to-server)
    nebo interního OMNIS JWT vydaného endpointy /api/auth/login a /api/auth/register.
    U JWT vždy ověřuje is_active, is_approved a aktuální roli v databázi.
    """
    service_keys = _candidate_service_keys()

    if _matches_service_key(x_omnis_api_key, service_keys):
        return AuthenticatedCaller(
            uid="service-sync-client",
            email=None,
            auth_method="api_key",
            role="ADMIN_OPERATOR",
        )

    if authorization and authorization.startswith("Bearer "):
        token = authorization[7:].strip()
        if _matches_service_key(token, service_keys):
            return AuthenticatedCaller(
                uid="service-sync-client",
                email=None,
                auth_method="bearer_api_key",
                role="ADMIN_OPERATOR",
            )

        jwt_payload = decode_access_token(token)
        if jwt_payload and jwt_payload.get("sub"):
            username = str(jwt_payload["sub"])
            db_user = await _resolve_active_db_user(username, db)
            if not db_user:
                raise HTTPException(
                    status_code=status.HTTP_401_UNAUTHORIZED,
                    detail="Uživatel pro předložený JWT token neexistuje.",
                )
            if not db_user.is_active:
                raise HTTPException(
                    status_code=status.HTTP_403_FORBIDDEN,
                    detail="Uživatelský účet byl deaktivován.",
                )
            if not db_user.is_approved:
                raise HTTPException(
                    status_code=status.HTTP_403_FORBIDDEN,
                    detail="Váš účet čeká na schválení administrátorem.",
                )

            raw_status = str(getattr(db_user, "account_status", None) or "").strip().upper()
            if not raw_status:
                raw_status = "ACTIVE" if (db_user.is_active and db_user.is_approved) else ("SUSPENDED" if not db_user.is_active else "PENDING_VERIFICATION")
            if raw_status != "ACTIVE":
                raise HTTPException(
                    status_code=status.HTTP_403_FORBIDDEN,
                    detail="Uživatelský účet není aktivní.",
                )

            db_tv = int(getattr(db_user, "token_version", 1) or 1)
            jwt_tv = jwt_payload.get("tv")
            if jwt_tv is None:
                if db_tv > 1:
                    raise HTTPException(
                        status_code=status.HTTP_401_UNAUTHORIZED,
                        detail="JWT token byl zneplatněn (chybí token_version).",
                    )
            else:
                try:
                    parsed_tv = int(jwt_tv)
                except (TypeError, ValueError) as exc:
                    raise HTTPException(
                        status_code=status.HTTP_401_UNAUTHORIZED,
                        detail="Neplatný claim token_version.",
                    ) from exc
                if parsed_tv != db_tv:
                    raise HTTPException(
                        status_code=status.HTTP_401_UNAUTHORIZED,
                        detail="JWT token byl zneplatněn (token_version mismatch).",
                    )

            sid = jwt_payload.get("sid")
            if sid and db is not None:
                from backend.database import is_mock_session
                from backend.models_iam import UserSession

                if not is_mock_session(db):
                    sess_res = await db.execute(
                        select(UserSession).where(
                            UserSession.id == str(sid),
                            UserSession.user_id == str(db_user.id),
                        )
                    )
                    sess = sess_res.scalar_one_or_none()
                    now_utc = datetime.now(timezone.utc)
                    sess_exp = None
                    if sess is not None and sess.expires_at is not None:
                        sess_exp = sess.expires_at if sess.expires_at.tzinfo else sess.expires_at.replace(tzinfo=timezone.utc)
                    if sess is None or sess.revoked_at is not None or (sess_exp is not None and sess_exp <= now_utc):
                        raise HTTPException(
                            status_code=status.HTTP_401_UNAUTHORIZED,
                            detail="Relace byla ukončena nebo expirovala.",
                        )
                    raw_jti = jwt_payload.get("jti")
                    if raw_jti:
                        jti_hash = hashlib.sha256(str(raw_jti).encode("utf-8")).hexdigest()
                        if not hmac.compare_digest(jti_hash, str(sess.jti_hash)):
                            raise HTTPException(
                                status_code=status.HTTP_401_UNAUTHORIZED,
                                detail="Token jti neodpovídá aktivní relaci.",
                            )

            raw_role = str(db_user.role or "STANDARD_USER").strip().upper()
            resolved_role = raw_role if raw_role in ("ADMIN_OPERATOR", "AUDITOR") else "STANDARD_USER"
            return AuthenticatedCaller(
                uid=str(db_user.id),
                email=db_user.email or jwt_payload.get("email"),
                auth_method="jwt",
                role=resolved_role,
            )

    raise HTTPException(
        status_code=status.HTTP_401_UNAUTHORIZED,
        detail="Neplatný nebo chybějící autorizační Bearer token / X-OMNIS-API-KEY.",
    )
