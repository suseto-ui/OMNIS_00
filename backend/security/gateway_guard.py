"""
O.M.N.I.S. Sovereign Gateway Verification Guard (backend/security/gateway_guard.py)
"""

from __future__ import annotations

import hmac
import logging
import os
from dataclasses import dataclass
from typing import Optional

from fastapi import Header, HTTPException, status

from backend.config import get_settings
from backend.security.auth_utils import decode_access_token

logger = logging.getLogger("omnis.security.gateway_guard")


@dataclass(frozen=True)
class AuthenticatedCaller:
    uid: str
    email: Optional[str]
    auth_method: str
    role: str = "STANDARD_USER"

    @property
    def is_admin(self) -> bool:
        return self.role == "ADMIN_OPERATOR"


async def verify_omnis_auth(
    authorization: Optional[str] = Header(None),
    x_omnis_api_key: Optional[str] = Header(None, alias="X-OMNIS-API-KEY"),
) -> AuthenticatedCaller:
    """
    Ověřuje volajícího pomocí X-OMNIS-API-KEY / Bearer service API key
    nebo interního OMNIS JWT vydaného endpointy /api/auth/login a /api/auth/register.
    """
    settings = get_settings()

    configured_key = (
        os.getenv("OMNIS_GATEWAY_TOKEN")
        or os.getenv("OMNIS_SYNC_API_KEY")
        or settings.OMNIS_SYNC_API_KEY
        or ""
    ).strip()

    if configured_key and x_omnis_api_key and hmac.compare_digest(x_omnis_api_key.strip(), configured_key):
        return AuthenticatedCaller(
            uid="service-sync-client",
            email=None,
            auth_method="api_key",
            role="ADMIN_OPERATOR",
        )

    if authorization and authorization.startswith("Bearer "):
        token = authorization[7:].strip()
        if configured_key and hmac.compare_digest(token, configured_key):
            return AuthenticatedCaller(
                uid="service-sync-client",
                email=None,
                auth_method="bearer_api_key",
                role="ADMIN_OPERATOR",
            )

        jwt_payload = decode_access_token(token)
        if jwt_payload and jwt_payload.get("sub"):
            raw_role = str(jwt_payload.get("role") or "STANDARD_USER").strip().upper()
            resolved_role = "ADMIN_OPERATOR" if raw_role == "ADMIN_OPERATOR" else "STANDARD_USER"
            return AuthenticatedCaller(
                uid=str(jwt_payload["sub"]),
                email=jwt_payload.get("email"),
                auth_method="jwt",
                role=resolved_role,
            )

    raise HTTPException(
        status_code=status.HTTP_401_UNAUTHORIZED,
        detail="Neplatný nebo chybějící autorizační Bearer token / X-OMNIS-API-KEY.",
    )
