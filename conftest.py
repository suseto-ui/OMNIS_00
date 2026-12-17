"""
O.M.N.I.S. Pytest Configuration & Isolation Fixtures ([FIX-11]).
Umístěno v kořeni repozitáře, aby sdílené fixtury (`reset_omnis_runtime_state`,
`seed_authenticated_user`) platily jednotně pro `backend/` i `tests/`.
"""

from __future__ import annotations

import os
import uuid
from datetime import datetime, timezone
from typing import Callable, Dict, Tuple

import pytest


def _ensure_test_environment() -> None:
    os.environ.setdefault("ENV", "test")
    os.environ.setdefault("SECRET_KEY", "omnis-pytest-signing-secret-key-at-least-32-chars")
    os.environ.setdefault("AUDIT_HMAC_KEY", "omnis-pytest-audit-hmac-key-at-least-32-chars")
    os.environ.setdefault("OMNIS_SYNC_API_KEY", "omnis-pytest-sync-api-key-at-least-32-chars")
    os.environ.setdefault("VAULT_MASTER_KEY", "omnis-pytest-vault-master-key-at-least-32-chars")
    os.environ.setdefault("DATABASE_URL", "")
    os.environ.setdefault("ALLOWED_ORIGIN_REGEX", "")


def pytest_configure(config: pytest.Config) -> None:  # noqa: ARG001
    _ensure_test_environment()


@pytest.fixture(autouse=True)
def reset_omnis_runtime_state():
    """Obnoví čistý deterministický stav backendu před i po každém testu."""
    import backend.database as db_module
    from backend.auth_router import (
        reset_auth_rate_limiter_for_tests,
        reset_bootstrap_state_for_tests,
    )
    from backend.config import get_settings
    from backend.security import env_secrets
    from backend.security.in_memory_store import _COLLECTIONS
    from backend.security.rate_limit_guard import reset_rate_limiter_for_tests

    saved_db_url = db_module.DATABASE_URL
    saved_audit_url = db_module.AUDIT_DATABASE_URL
    saved_engine = db_module.engine
    saved_factory = db_module.async_session_factory
    saved_audit_engine = db_module.audit_engine
    saved_audit_factory = db_module.audit_session_factory

    def _clear_all() -> None:
        for collection in _COLLECTIONS.values():
            collection.clear()
        reset_bootstrap_state_for_tests()
        reset_auth_rate_limiter_for_tests()
        reset_rate_limiter_for_tests()
        get_settings.cache_clear()
        env_secrets._SECRET_CACHE.clear()

    _clear_all()
    yield
    _clear_all()

    db_module.DATABASE_URL = saved_db_url
    db_module.AUDIT_DATABASE_URL = saved_audit_url
    db_module.engine = saved_engine
    db_module.async_session_factory = saved_factory
    db_module.audit_engine = saved_audit_engine
    db_module.audit_session_factory = saved_audit_factory


@pytest.fixture
def seed_authenticated_user() -> Callable[..., Tuple[object, Dict[str, str]]]:
    """Vytvoří schváleného uživatele v mock úložišti a vrátí (User, Authorization headers)."""
    from backend.models import User
    from backend.security import create_access_token
    from backend.security.in_memory_store import fs_set_doc

    def _factory(
        *,
        username: str = "test_operator",
        email: str = "operator@omnis.local",
        role: str = "STANDARD_USER",
        is_approved: bool = True,
        is_active: bool = True,
    ) -> Tuple[User, Dict[str, str]]:
        uid = str(uuid.uuid4())
        user = User(
            id=uid,
            username=username,
            email=email,
            role=role,
            is_active=is_active,
            is_approved=is_approved,
            created_at=datetime.now(timezone.utc),
        )
        fs_set_doc(
            "users",
            uid,
            {
                "id": uid,
                "username": username,
                "email": email.lower(),
                "role": role,
                "is_active": is_active,
                "is_approved": is_approved,
                "created_at": datetime.now(timezone.utc).isoformat(),
            },
            merge=False,
        )
        token = create_access_token(data={"sub": username, "role": role, "email": email.lower()})
        return user, {"Authorization": f"Bearer {token}"}

    return _factory
