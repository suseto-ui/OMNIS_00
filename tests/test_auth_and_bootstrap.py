"""
[FIX-09][FIX-11] Testy autentizace, odstranění hardcoded admin e-mailu,
jednorázového kryptografického bootstrapu a fail-closed auth strategií.
"""

from __future__ import annotations

import hashlib
import pytest
from fastapi.testclient import TestClient

import backend.auth_router as auth_router_module
from backend.auth_strategy import (
    AdminOperatorStrategy,
    AuditorStrategy,
    StandardUserStrategy,
)
from backend.main import app
from backend.security import decode_access_token
from backend.security.in_memory_store import fs_list_collection


def test_register_rejects_passwords_shorter_than_12_chars() -> None:
    client = TestClient(app)

    weak_resp = client.post(
        "/api/auth/register",
        json={
            "username": "weak_user",
            "email": "weak@example.com",
            "password": "TooShort1!",
        },
    )
    assert weak_resp.status_code == 400
    assert "12" in weak_resp.json()["detail"]

    strong_resp = client.post(
        "/api/auth/register",
        json={
            "username": "strong_user",
            "email": "strong@example.com",
            "password": "StrongPassphrase!2026",
        },
    )
    assert strong_resp.status_code == 200
    data = strong_resp.json()
    assert data["role"] == "STANDARD_USER"
    assert data["status"] == "pending"
    assert data["access_token"] == ""


def test_removed_hardcoded_admin_email_cannot_self_escalate(monkeypatch: pytest.MonkeyPatch) -> None:
    client = TestClient(app)

    reg_resp = client.post(
        "/api/auth/register",
        json={
            "username": "legacy_email_user",
            "email": "susetofu@gmail.com",
            "password": "StrongPassphrase!2026",
        },
    )
    assert reg_resp.status_code == 200
    assert reg_resp.json()["role"] == "STANDARD_USER"
    assert reg_resp.json()["status"] == "pending"

    monkeypatch.setattr(
        auth_router_module,
        "_verify_google_oauth_token",
        lambda _raw: {
            "email": "susetofu@gmail.com",
            "email_verified": True,
            "sub": "google-legacy-sub-001",
            "name": "Suseto",
        },
    )
    oauth_resp = client.post("/api/auth/google", json={"id_token": "valid-mocked-id-token"})
    assert oauth_resp.status_code == 403
    assert "schválení" in oauth_resp.json()["detail"].lower()

    stored_users = fs_list_collection("users")
    assert all(u["role"] == "STANDARD_USER" and u["is_approved"] is False for u in stored_users)


def test_admin_bootstrap_requires_valid_token_email_and_locks_after_first_use(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    client = TestClient(app)
    payload = {
        "username": "root_operator",
        "email": "secops-admin@omnis-security.org",
        "password": "AdminBootstrapStrongPass!2026",
        "bootstrap_token": "bootstrap-secret-token-value-12345",
    }

    # 1. Bez nakonfigurovaného ADMIN_BOOTSTRAP_TOKEN je endpoint zablokován
    monkeypatch.delenv("ADMIN_BOOTSTRAP_TOKEN", raising=False)
    monkeypatch.delenv("BOOTSTRAP_ADMIN_EMAIL", raising=False)
    disabled_resp = client.post("/api/auth/bootstrap-admin", json=payload)
    assert disabled_resp.status_code == 403

    # 2. Nesprávný token nebo nesouhlasící BOOTSTRAP_ADMIN_EMAIL -> HTTP 403
    monkeypatch.setenv("ADMIN_BOOTSTRAP_TOKEN", "bootstrap-secret-token-value-12345")
    monkeypatch.setenv("BOOTSTRAP_ADMIN_EMAIL", "secops-admin@omnis-security.org")

    wrong_token = client.post(
        "/api/auth/bootstrap-admin",
        json={**payload, "bootstrap_token": "wrong-bootstrap-token-value-99999"},
    )
    assert wrong_token.status_code == 403

    wrong_email = client.post(
        "/api/auth/bootstrap-admin",
        json={**payload, "email": "intruder@omnis-security.org"},
    )
    assert wrong_email.status_code == 403

    # 3. Platný jednorázový bootstrap uspěje (HTTP 201) a vrátí ADMIN_OPERATOR JWT
    ok_resp = client.post("/api/auth/bootstrap-admin", json=payload)
    assert ok_resp.status_code == 201
    token_data = ok_resp.json()
    assert token_data["role"] == "ADMIN_OPERATOR"
    claims = decode_access_token(token_data["access_token"])
    assert claims is not None
    assert claims["sub"] == "root_operator"
    assert claims["role"] == "ADMIN_OPERATOR"

    # 4. Opakovaný pokus selže s HTTP 409 Conflict (in-memory lock)
    second_resp = client.post("/api/auth/bootstrap-admin", json=payload)
    assert second_resp.status_code == 409

    # 5. I po resetu in-memory příznaku brání existující ADMIN_OPERATOR v DB/úložišti opakování (HTTP 409)
    auth_router_module.reset_bootstrap_state_for_tests()
    third_resp = client.post(
        "/api/auth/bootstrap-admin",
        json={**payload, "username": "second_admin"},
    )
    assert third_resp.status_code == 409


def test_auth_strategies_fail_closed_without_valid_sha256_hash(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    for env_key in ("OMNIS_ADMIN_SECRET_HASHES", "OMNIS_USER_SECRET_HASHES", "OMNIS_AUDITOR_SECRET_HASHES"):
        monkeypatch.delenv(env_key, raising=False)

    strategies = (AdminOperatorStrategy(), StandardUserStrategy(), AuditorStrategy())
    for strategy in strategies:
        assert strategy.validate_credentials("") is False
        assert strategy.validate_credentials("   ") is False
        assert strategy.validate_credentials("arbitrary-unconfigured-secret") is False

    user_secret = "user-runtime-secret-xyz"
    auditor_secret = "auditor-runtime-secret-xyz"
    admin_secret = "admin-runtime-secret-xyz"

    monkeypatch.setenv("OMNIS_USER_SECRET_HASHES", hashlib.sha256(user_secret.encode()).hexdigest())
    monkeypatch.setenv("OMNIS_AUDITOR_SECRET_HASHES", hashlib.sha256(auditor_secret.encode()).hexdigest())
    monkeypatch.setenv("OMNIS_ADMIN_SECRET_HASHES", hashlib.sha256(admin_secret.encode()).hexdigest())

    assert StandardUserStrategy().validate_credentials(user_secret) is True
    assert StandardUserStrategy().validate_credentials("wrong-secret") is False
    assert AuditorStrategy().validate_credentials(auditor_secret) is True
    assert AuditorStrategy().validate_credentials("wrong-secret") is False
    assert AdminOperatorStrategy().validate_credentials(admin_secret) is True
    assert AdminOperatorStrategy().validate_credentials("wrong-secret") is False
