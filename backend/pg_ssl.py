"""
O.M.N.I.S. PostgreSQL TLS / SSL Helper (backend/pg_ssl.py)
Pure-stdlib helper (no SQLAlchemy dependency) enforcing fail-closed certificate verification
when ENV == "production". Re-exported by backend.database.
"""

from __future__ import annotations

import os
import ssl
from typing import Optional


def _is_production_env() -> bool:
    return os.getenv("ENV", "development").strip().lower() == "production"


def build_pg_ssl_context(url: str) -> Optional[ssl.SSLContext]:
    """Builds a verified TLS SSLContext for PostgreSQL connections, forbidding CERT_NONE in production."""
    if not url or "sqlite" in url:
        return None
    allow_self_signed = os.getenv("DB_SSL_ALLOW_SELF_SIGNED", "").lower() in ("1", "true", "yes")
    ca_path = os.getenv("DB_SSL_CA", "").strip()
    if ca_path:
        return ssl.create_default_context(cafile=ca_path)
    if "neon.tech" in url or "sslmode=require" in url or "ssl=require" in url:
        if allow_self_signed and _is_production_env():
            raise RuntimeError(
                "SECURITY_VIOLATION: DB_SSL_ALLOW_SELF_SIGNED cannot disable TLS verification in production."
            )
        ssl_ctx = ssl.create_default_context()
        if allow_self_signed:
            ssl_ctx.check_hostname = False
            ssl_ctx.verify_mode = ssl.CERT_NONE
        return ssl_ctx
    return None
