"""
[FIX-01][FIX-05][FIX-06][FIX-11] Testy Fail-Fast produkční DB a Liveness/Readiness sond.
Ověřuje:
1. V ENV=production je zakázán _MockSession, _NullSessionFactory a _SyncMockSession.
2. Nedostupná nebo nenakonfigurovaná PostgreSQL v produkci vyvolá deterministický pád při startu.
3. /livez vrací 200 OK pro běžící ASGI proces, zatímco /readyz vrací 503 při mocku,
   neinicializovaném vaultu/migracích nebo selhání SELECT 1, a 200 OK při živém spojení.
"""

from __future__ import annotations

import asyncio
import pytest
from fastapi.testclient import TestClient
from sqlalchemy import text
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine

import backend.database as db_module
from backend.config import get_settings
from backend.database import DatabaseUnavailableError, SessionLocal, _MockSession, _NullSessionFactory
from backend.main import app


def _set_valid_production_secrets(monkeypatch: pytest.MonkeyPatch, db_url: str) -> None:
    monkeypatch.setenv("ENV", "production")
    monkeypatch.setenv("SECRET_KEY", "prod-test-signing-key-with-high-entropy-987654321")
    monkeypatch.setenv("AUDIT_HMAC_KEY", "prod-test-audit-hmac-key-with-entropy-987654321")
    monkeypatch.setenv("OMNIS_SYNC_API_KEY", "prod-test-sync-api-key-with-entropy-987654321")
    monkeypatch.setenv("VAULT_MASTER_KEY", "prod-test-vault-master-key-entropy-987654321")
    monkeypatch.setenv("DATABASE_URL", db_url)
    get_settings.cache_clear()


def test_production_forbids_mock_fallback_and_missing_database_url(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("ENV", "production")
    monkeypatch.setenv("DATABASE_URL", "")
    monkeypatch.setenv("OMNIS_DATABASE_URL", "")

    with pytest.raises(RuntimeError, match="mock fallback je v produkci zakázán"):
        db_module.configure_database(raw_database_url="", env="production")

    with pytest.raises(DatabaseUnavailableError):
        _MockSession()

    with pytest.raises(DatabaseUnavailableError):
        _NullSessionFactory()()

    with pytest.raises(DatabaseUnavailableError):
        SessionLocal()

    db_module.engine = None
    db_module.async_session_factory = None

    with pytest.raises(RuntimeError, match="Cannot run init_db"):
        asyncio.run(db_module.init_db())

    async def _consume_get_db() -> None:
        async for _ in db_module.get_db():
            pass

    with pytest.raises(DatabaseUnavailableError):
        asyncio.run(_consume_get_db())


def test_production_lifespan_fails_fast_when_postgres_unreachable(monkeypatch: pytest.MonkeyPatch) -> None:
    unreachable_url = "postgresql+asyncpg://omnis_app:StrongPass2026!@127.0.0.1:59999/omnis_prod"
    _set_valid_production_secrets(monkeypatch, unreachable_url)
    db_module.configure_database(raw_database_url=unreachable_url, env="production")

    try:
        with pytest.raises(Exception):
            with TestClient(app):
                pass
        assert getattr(app.state, "ready", False) is False
    finally:
        if db_module.engine is not None:
            asyncio.run(db_module.engine.dispose())


def test_production_db_dependency_returns_http_503_when_engine_missing(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _set_valid_production_secrets(monkeypatch, "postgresql+asyncpg://omnis:StrongPass2026!@127.0.0.1:5432/omnis")
    db_module.engine = None
    db_module.async_session_factory = None

    client = TestClient(app)
    resp = client.get("/api/v1/client-gate")
    assert resp.status_code == 503
    body = resp.json()
    assert body["type"] == "DatabaseUnavailableError"


def test_livez_200_and_readyz_503_when_mock_or_flags_incomplete() -> None:
    with TestClient(app) as client:
        live = client.get("/livez")
        assert live.status_code == 200
        assert live.json()["status"] == "alive"

        ready = client.get("/readyz")
        assert ready.status_code == 503
        payload = ready.json()
        assert payload["status"] == "not_ready"
        assert "database_mock_or_unconfigured" in payload["reasons"]

        app.state.ready = False
        app.state.vault_loaded = False
        app.state.migrations_applied = False
        degraded = client.get("/readyz")
        assert degraded.status_code == 503
        reasons = degraded.json()["reasons"]
        assert "app_not_ready" in reasons
        assert "vault_not_loaded" in reasons
        assert "migrations_not_applied" in reasons


def test_readyz_returns_200_with_live_db_and_503_when_select_1_fails() -> None:
    sqlite_engine = create_async_engine("sqlite+aiosqlite:///:memory:", echo=False)
    sqlite_factory = async_sessionmaker(bind=sqlite_engine, class_=AsyncSession, expire_on_commit=False)

    async def _smoke_select() -> None:
        async with sqlite_factory() as s:
            await s.execute(text("SELECT 1"))

    asyncio.run(_smoke_select())

    try:
        db_module.engine = sqlite_engine
        db_module.async_session_factory = sqlite_factory
        app.state.ready = True
        app.state.vault_loaded = True
        app.state.migrations_applied = True

        client = TestClient(app)
        ok_resp = client.get("/readyz")
        assert ok_resp.status_code == 200
        ok_body = ok_resp.json()
        assert ok_body["status"] == "ready"
        assert ok_body["database"] == "connected"

        class _BrokenSession:
            async def __aenter__(self):
                return self

            async def __aexit__(self, exc_type, exc, tb):
                return False

            async def execute(self, *_args, **_kwargs):
                raise RuntimeError("Simulated PostgreSQL socket drop")

        db_module.async_session_factory = lambda: _BrokenSession()
        fail_resp = client.get("/readyz")
        assert fail_resp.status_code == 503
        assert "database_query_failed" in fail_resp.json()["reasons"]
    finally:
        asyncio.run(sqlite_engine.dispose())


def test_dockerfile_entrypoint_target_and_reexport_parity() -> None:
    import importlib
    from pathlib import Path

    dockerfile_text = (Path(__file__).resolve().parents[1] / "Dockerfile").read_text(encoding="utf-8")
    assert "backend.main:app" in dockerfile_text
    module_name, attr_name = "backend.main:app".split(":", 1)
    loaded_mod = importlib.import_module(module_name)
    loaded_app = getattr(loaded_mod, attr_name)
    assert loaded_app is app

    compat_mod = importlib.import_module("backend.app.main")
    assert compat_mod.app is loaded_app
    assert callable(compat_mod.healthz)
