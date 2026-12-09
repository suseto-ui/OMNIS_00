"""
[FIX-03][FIX-11] Testy uzavřené CORS politiky.
Ověřuje:
1. Produkční nastavení povoluje výhradně přesný origin https://omnisbysuseto.duckdns.org a bez regex wildcardů.
2. Cizí subdomény *.duckdns.org, *.run.app a podobné podvržené originy jsou zamítnuty.
3. allow_credentials zůstává False (žádná hlavička Access-Control-Allow-Credentials: true).
"""

from __future__ import annotations

import pytest
from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware
from fastapi.testclient import TestClient

from backend.config import DEFAULT_PRODUCTION_ORIGIN, OmnisSettings
from backend.main import app


def test_production_settings_enforce_exact_origin_and_disable_wildcards(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setenv("ENV", "production")
    monkeypatch.delenv("ALLOWED_ORIGINS", raising=False)
    monkeypatch.delenv("ALLOWED_ORIGIN_REGEX", raising=False)

    prod_settings = OmnisSettings()
    assert prod_settings.is_production is True
    assert prod_settings.allowed_origins_list() == [DEFAULT_PRODUCTION_ORIGIN]
    assert prod_settings.allowed_origin_regex_or_none() is None

    monkeypatch.setenv("ALLOWED_ORIGINS", "*, https://omnisbysuseto.duckdns.org/")
    wildcard_stripped = OmnisSettings()
    assert wildcard_stripped.allowed_origins_list() == [DEFAULT_PRODUCTION_ORIGIN]


@pytest.mark.parametrize(
    "untrusted_origin",
    [
        "https://evil.duckdns.org",
        "https://attacker.run.app",
        "https://omnis-backend-fake.europe-west3.run.app",
        "https://omnisbysuseto.duckdns.org.evil.com",
        "http://omnisbysuseto.duckdns.org",
        "https://malicious.example",
    ],
)
def test_main_app_rejects_untrusted_duckdns_and_run_app_origins(untrusted_origin: str) -> None:
    client = TestClient(app)

    preflight = client.options(
        "/livez",
        headers={
            "Origin": untrusted_origin,
            "Access-Control-Request-Method": "GET",
            "Access-Control-Request-Headers": "Authorization,Content-Type",
        },
    )
    assert "access-control-allow-origin" not in preflight.headers

    get_resp = client.get("/livez", headers={"Origin": untrusted_origin})
    assert get_resp.status_code == 200
    assert "access-control-allow-origin" not in get_resp.headers


def test_main_app_allows_exact_origin_without_credentials() -> None:
    client = TestClient(app)

    preflight = client.options(
        "/livez",
        headers={
            "Origin": DEFAULT_PRODUCTION_ORIGIN,
            "Access-Control-Request-Method": "POST",
            "Access-Control-Request-Headers": "Authorization,Content-Type",
        },
    )
    assert preflight.status_code == 200
    assert preflight.headers.get("access-control-allow-origin") == DEFAULT_PRODUCTION_ORIGIN
    assert preflight.headers.get("access-control-allow-credentials") != "true"

    get_resp = client.get("/livez", headers={"Origin": DEFAULT_PRODUCTION_ORIGIN})
    assert get_resp.status_code == 200
    assert get_resp.headers.get("access-control-allow-origin") == DEFAULT_PRODUCTION_ORIGIN
    assert "access-control-allow-credentials" not in get_resp.headers


def test_production_cors_configuration_also_rejects_localhost(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("ENV", "production")
    monkeypatch.delenv("ALLOWED_ORIGINS", raising=False)
    monkeypatch.delenv("ALLOWED_ORIGIN_REGEX", raising=False)
    prod_settings = OmnisSettings()

    prod_app = FastAPI()
    prod_app.add_middleware(
        CORSMiddleware,
        allow_origins=prod_settings.allowed_origins_list(),
        allow_origin_regex=prod_settings.allowed_origin_regex_or_none(),
        allow_credentials=False,
        allow_methods=["GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"],
        allow_headers=["Authorization", "Content-Type"],
    )

    @prod_app.get("/ping")
    async def _ping() -> dict[str, str]:
        return {"ok": "true"}

    client = TestClient(prod_app)
    assert (
        client.get("/ping", headers={"Origin": DEFAULT_PRODUCTION_ORIGIN}).headers.get("access-control-allow-origin")
        == DEFAULT_PRODUCTION_ORIGIN
    )
    assert "access-control-allow-origin" not in client.get("/ping", headers={"Origin": "http://localhost:3000"}).headers
    assert "access-control-allow-origin" not in client.get("/ping", headers={"Origin": "https://evil.duckdns.org"}).headers
