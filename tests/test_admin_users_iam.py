"""
OMNIS v4.5.0-GA — Kompletní testovací sada pro Zero-Trust IAM, správu relací,
perzistentní denní kvóty, four-eyes workflow, GDPR tombstone a migraci 0004.
"""

from __future__ import annotations

import asyncio
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Dict

import pytest
from alembic import command
from alembic.config import Config
from fastapi import HTTPException
from fastapi.testclient import TestClient
from sqlalchemy import create_engine, inspect, select, text

import backend.admin_users_router as iam_router_module
import backend.auth_router as auth_module
import backend.database as db_module
from backend.main import app
from backend.models import User, UserProfile, ZkAuditLedgerEntry
from backend.models_iam import UserQuotaUsageDaily
from backend.security import create_access_token, get_password_hash
from backend.security.gateway_guard import verify_omnis_auth
from backend.security.rate_limit_guard import check_and_consume_persistent_quota
from backend.security.zk_ledger_service import ZkAuditLedgerService

ADMIN1_PASS = "AdminOneStrong!2026"
ADMIN2_PASS = "AdminTwoStrong!2026"
STD_PASS = "StandardUserStrong!2026"
SYNC_KEY = "omnis-m2m-sync-test-key-secret-012345"


def _init_sqlite_db(tmp_path: Path, name: str = "iam_test.db") -> str:
    db_url = f"sqlite+aiosqlite:///{tmp_path / name}"
    db_module.configure_database(raw_database_url=db_url, raw_audit_url=db_url, env="test")
    asyncio.run(db_module.init_db())
    return db_url


def _dispose_sqlite_db() -> None:
    async def _cleanup() -> None:
        if db_module.engine is not None:
            await db_module.engine.dispose()
        if db_module.audit_engine is not None:
            await db_module.audit_engine.dispose()

    asyncio.run(_cleanup())


def _seed_users_and_login(client: TestClient) -> Dict[str, Dict[str, str]]:
    async def _seed() -> None:
        async with db_module.async_session_factory() as s:
            u_admin1 = User(
                id="iam-admin-1",
                username="iam_admin1",
                email="admin1@omnis.local",
                hashed_password=get_password_hash(ADMIN1_PASS),
                role="ADMIN_OPERATOR",
                is_active=True,
                is_approved=True,
                account_status="ACTIVE",
                token_version=1,
            )
            u_admin2 = User(
                id="iam-admin-2",
                username="iam_admin2",
                email="admin2@omnis.local",
                hashed_password=get_password_hash(ADMIN2_PASS),
                role="ADMIN_OPERATOR",
                is_active=True,
                is_approved=True,
                account_status="ACTIVE",
                token_version=1,
            )
            u_std = User(
                id="iam-std-1",
                username="iam_std1",
                email="alice.secret@example.org",
                hashed_password=get_password_hash(STD_PASS),
                role="STANDARD_USER",
                is_active=True,
                is_approved=True,
                account_status="ACTIVE",
                token_version=1,
            )
            s.add_all([u_admin1, u_admin2, u_std])
            await s.flush()
            s.add_all(
                [
                    UserProfile(user_id=u_admin1.id, bio="Principal Operator"),
                    UserProfile(user_id=u_admin2.id, bio="Secondary Operator"),
                    UserProfile(user_id=u_std.id, bio="Confidential User Bio", avatar_url="https://example.org/avatar.png"),
                ]
            )
            await s.commit()

    asyncio.run(_seed())
    auth_module.reset_auth_rate_limiter_for_tests()
    iam_router_module.reset_bulk_previews_for_tests()

    def _login(username: str, password: str, app_ver: str = "450") -> Dict[str, str]:
        resp = client.post(
            "/api/auth/login",
            json={"username": username, "password": password},
            headers={"X-Omnis-Client-Version": app_ver},
        )
        assert resp.status_code == 200, resp.text
        tok = resp.json()["access_token"]
        return {"token": tok, "Authorization": f"Bearer {tok}"}

    a1 = _login("iam_admin1", ADMIN1_PASS)
    a2 = _login("iam_admin2", ADMIN2_PASS)
    std = _login("iam_std1", STD_PASS, app_ver="390")
    return {
        "admin1": {"Authorization": a1["Authorization"]},
        "admin1_raw": {"token": a1["token"]},
        "admin2": {"Authorization": a2["Authorization"]},
        "std": {"Authorization": std["Authorization"]},
        "std_raw": {"token": std["token"]},
    }


def test_iam_extra_forbid_and_validation(tmp_path: Path) -> None:
    _init_sqlite_db(tmp_path, "iam_validation.db")
    try:
        client = TestClient(app)
        actors = _seed_users_and_login(client)

        # extra="forbid" rejected with 422
        r_extra = client.patch(
            "/api/admin/iam/users/iam-std-1/status",
            headers=actors["admin1"],
            json={
                "target_status": "SUSPENDED",
                "reason": "Testing strict payload check",
                "unexpected_field": "evil",
            },
        )
        assert r_extra.status_code == 422

        # Quota boost with past boost_expires_at rejected with 422
        past_dt = (datetime.now(timezone.utc) - timedelta(hours=1)).isoformat()
        r_past = client.put(
            "/api/admin/iam/users/iam-std-1/quota",
            headers=actors["admin1"],
            json={
                "daily_token_budget": 500_000,
                "boost_expires_at": past_dt,
                "reason": "Expired boost must fail",
            },
        )
        assert r_past.status_code == 422

        # Setting quota to 0 without step-up rejected with 422
        r_zero = client.put(
            "/api/admin/iam/users/iam-std-1/quota",
            headers=actors["admin1"],
            json={
                "daily_token_budget": 0,
                "reason": "Zeroing quota without step up",
            },
        )
        assert r_zero.status_code == 422
    finally:
        _dispose_sqlite_db()


def test_iam_rejects_m2m_service_sync_api_key(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("OMNIS_SYNC_API_KEY", SYNC_KEY)
    _init_sqlite_db(tmp_path, "iam_m2m.db")
    try:
        client = TestClient(app)
        _seed_users_and_login(client)

        # X-OMNIS-API-KEY header rejected with 403
        r_hdr = client.patch(
            "/api/admin/iam/users/iam-std-1/status",
            headers={"X-OMNIS-API-KEY": SYNC_KEY},
            json={"target_status": "SUSPENDED", "reason": "M2M key must never mutate IAM"},
        )
        assert r_hdr.status_code == 403
        assert "M2M_API_KEY_FORBIDDEN" in r_hdr.text

        # Bearer service API key rejected with 403
        r_bearer = client.get(
            "/api/admin/iam/users",
            headers={"Authorization": f"Bearer {SYNC_KEY}"},
        )
        assert r_bearer.status_code == 403
    finally:
        _dispose_sqlite_db()


def test_iam_anti_self_lockout_and_last_admin_protection(tmp_path: Path) -> None:
    _init_sqlite_db(tmp_path, "iam_last_admin.db")
    try:
        client = TestClient(app)
        actors = _seed_users_and_login(client)

        # Anti-self-lockout: admin1 cannot suspend self or demote self
        r_self_susp = client.patch(
            "/api/admin/iam/users/iam-admin-1/status",
            headers=actors["admin1"],
            json={"target_status": "SUSPENDED", "reason": "Attempt self suspend"},
        )
        assert r_self_susp.status_code == 403

        r_self_demote = client.patch(
            "/api/admin/iam/users/iam-admin-1/role",
            headers=actors["admin1"],
            json={
                "new_role": "STANDARD_USER",
                "reason": "Attempt self demote",
                "step_up_password": ADMIN1_PASS,
            },
        )
        assert r_self_demote.status_code == 403

        # admin1 suspends admin2 -> allowed (admin1 remains active)
        r_susp_2 = client.patch(
            "/api/admin/iam/users/iam-admin-2/status",
            headers=actors["admin1"],
            json={"target_status": "SUSPENDED", "reason": "Temporary maintenance window"},
        )
        assert r_susp_2.status_code == 200

        # Direct DB check: protect last active admin even from another admin call path
        async def _verify_last_admin_guard() -> None:
            async with db_module.async_session_factory() as s:
                a1 = (await s.execute(select(User).where(User.id == "iam-admin-1"))).scalar_one()
                with pytest.raises(HTTPException) as exc_info:
                    await iam_router_module._lock_and_check_last_admin(s, a1)
                assert exc_info.value.status_code == 409
                assert "LAST_ACTIVE_ADMIN_PROTECTED" in str(exc_info.value.detail)

        asyncio.run(_verify_last_admin_guard())
    finally:
        _dispose_sqlite_db()


def test_iam_four_eyes_approval_workflow(tmp_path: Path) -> None:
    _init_sqlite_db(tmp_path, "iam_four_eyes.db")
    try:
        client = TestClient(app)
        actors = _seed_users_and_login(client)

        # admin1 requests promoting iam-std-1 to ADMIN_OPERATOR -> pending approval
        r_req = client.patch(
            "/api/admin/iam/users/iam-std-1/role",
            headers=actors["admin1"],
            json={
                "new_role": "ADMIN_OPERATOR",
                "reason": "On-call rotation promotion",
                "step_up_password": ADMIN1_PASS,
            },
        )
        assert r_req.status_code == 200
        body = r_req.json()
        assert body["approval_required"] is True
        approval_id = body["approval_request_id"]
        assert approval_id is not None

        # Self-approval by admin1 MUST fail (403)
        r_self = client.post(
            f"/api/admin/iam/approvals/{approval_id}/approve",
            headers=actors["admin1"],
            json={"decision_note": "Trying to self approve", "step_up_password": ADMIN1_PASS},
        )
        assert r_self.status_code == 403
        assert "FOUR_EYES_VIOLATION" in r_self.text

        # Second admin approves -> succeeds and increments token_version
        r_ok = client.post(
            f"/api/admin/iam/approvals/{approval_id}/approve",
            headers=actors["admin2"],
            json={"decision_note": "Verified ticket and rotated access", "step_up_password": ADMIN2_PASS},
        )
        assert r_ok.status_code == 200
        assert r_ok.json()["status"] == "approved"
        assert r_ok.json()["token_version"] == 2
        assert r_ok.json()["revoked_sessions_count"] >= 1
    finally:
        _dispose_sqlite_db()


def test_iam_token_version_and_session_revocation_both_paths(tmp_path: Path) -> None:
    _init_sqlite_db(tmp_path, "iam_revocation.db")
    try:
        client = TestClient(app)
        actors = _seed_users_and_login(client)
        std_token = actors["std_raw"]["token"]

        # Valid before revocation
        assert client.get("/api/user/profile", headers=actors["std"]).status_code == 200

        # List sessions and revoke single session -> immediate 401 on BOTH get_current_user and verify_omnis_auth
        sessions_resp = client.get("/api/admin/iam/users/iam-std-1/sessions", headers=actors["admin1"])
        assert sessions_resp.status_code == 200
        assert len(sessions_resp.json()) >= 1
        sid = sessions_resp.json()[0]["id"]

        r_rev = client.delete(
            f"/api/admin/iam/users/iam-std-1/sessions/{sid}",
            headers=actors["admin1"],
            params={"reason": "Lost device remote logout"},
        )
        assert r_rev.status_code == 200
        assert client.get("/api/user/profile", headers=actors["std"]).status_code == 401

        async def _check_gateway_guard(tok: str) -> None:
            async with db_module.async_session_factory() as s:
                with pytest.raises(HTTPException) as exc:
                    await verify_omnis_auth(authorization=f"Bearer {tok}", x_omnis_api_key=None, db=s)
                assert exc.value.status_code == 401

        asyncio.run(_check_gateway_guard(std_token))

        # Login again, then kill-all increments token_version -> even bare token without sid is rejected
        relogin = client.post("/api/auth/login", json={"username": "iam_std1", "password": STD_PASS})
        assert relogin.status_code == 200
        tok2 = relogin.json()["access_token"]
        bare_legacy_tok = create_access_token({"sub": "iam_std1", "role": "STANDARD_USER"})

        r_kill = client.post(
            "/api/admin/iam/users/iam-std-1/sessions/kill-all",
            headers=actors["admin1"],
            json={"reason": "Suspected session hijack", "zero_daily_quota": False},
        )
        assert r_kill.status_code == 200
        assert r_kill.json()["token_version"] == 2

        assert client.get("/api/user/profile", headers={"Authorization": f"Bearer {tok2}"}).status_code == 401
        assert client.get("/api/user/profile", headers={"Authorization": f"Bearer {bare_legacy_tok}"}).status_code == 401
        asyncio.run(_check_gateway_guard(tok2))
        asyncio.run(_check_gateway_guard(bare_legacy_tok))
    finally:
        _dispose_sqlite_db()


def test_iam_persistent_daily_quota_and_429_headers(tmp_path: Path) -> None:
    _init_sqlite_db(tmp_path, "iam_quota.db")
    try:
        client = TestClient(app)
        actors = _seed_users_and_login(client)

        # Configure tight daily quota override (100 tokens)
        r_pol = client.put(
            "/api/admin/iam/users/iam-std-1/quota",
            headers=actors["admin1"],
            json={"daily_token_budget": 100, "rpm_limit": 5, "reason": "Tight quota verification"},
        )
        assert r_pol.status_code == 200
        assert r_pol.json()["effective_daily_token_budget"] == 100

        async def _consume() -> None:
            async with db_module.async_session_factory() as s:
                res1 = await check_and_consume_persistent_quota(
                    s, user_id="iam-std-1", role="STANDARD_USER", estimated_tokens=70
                )
                assert res1["remaining_tokens"] == 30
                assert res1["headers"]["X-RateLimit-Limit"] == "100"

                with pytest.raises(HTTPException) as exc:
                    await check_and_consume_persistent_quota(
                        s, user_id="iam-std-1", role="STANDARD_USER", estimated_tokens=50
                    )
                assert exc.value.status_code == 429
                hdrs = exc.value.headers or {}
                assert hdrs["X-RateLimit-Limit"] == "100"
                assert hdrs["X-RateLimit-Remaining"] == "0"
                retry_after = int(hdrs["Retry-After"])
                assert 1 <= retry_after <= 86400

                row = (
                    await s.execute(select(UserQuotaUsageDaily).where(UserQuotaUsageDaily.user_id == "iam-std-1"))
                ).scalar_one()
                assert row.total_tokens_used == 70
                assert row.blocked_429_count == 1

        asyncio.run(_consume())

        # Admin resets daily quota
        r_reset = client.post(
            "/api/admin/iam/users/iam-std-1/quota/reset-daily",
            headers=actors["admin1"],
            json={"reason": "Customer support quota reset"},
        )
        assert r_reset.status_code == 200
        q_after = client.get("/api/admin/iam/users/iam-std-1/quota", headers=actors["admin1"]).json()
        assert q_after["total_tokens_used"] == 0
    finally:
        _dispose_sqlite_db()


def test_iam_bulk_dry_run_commit_gdpr_tombstone_and_lockdown(tmp_path: Path) -> None:
    _init_sqlite_db(tmp_path, "iam_bulk_gdpr.db")
    try:
        client = TestClient(app)
        actors = _seed_users_and_login(client)

        # Notes & directory PII masking
        r_note = client.post(
            "/api/admin/iam/users/iam-std-1/notes",
            headers=actors["admin1"],
            json={"tag": "BETA_TESTER", "note_text": "Contact alice.secret@example.org at 192.168.10.20"},
        )
        assert r_note.status_code == 201
        assert "alice.secret@example.org" not in r_note.json()["note_text"]
        assert "192.168.10.20" not in r_note.json()["note_text"]

        dir_resp = client.get("/api/admin/iam/users", headers=actors["admin1"])
        assert dir_resp.status_code == 200
        assert "alice.secret@example.org" not in dir_resp.text
        assert "hashed_password" not in dir_resp.text

        # Bulk dry-run + commit killing sessions below app_version_code 400
        dry = client.post(
            "/api/admin/iam/users/bulk/dry-run",
            headers=actors["admin1"],
            json={
                "action": "KILL_SESSIONS_BELOW_VERSION",
                "min_supported_version_code": 400,
                "reason": "Retiring legacy Android builds",
            },
        )
        assert dry.status_code == 200
        dry_body = dry.json()
        assert dry_body["target_count"] == 1
        assert "iam-std-1" in dry_body["sample_target_ids"]

        commit = client.post(
            "/api/admin/iam/users/bulk/commit",
            headers=actors["admin1"],
            json={
                "action": "KILL_SESSIONS_BELOW_VERSION",
                "preview_token": dry_body["preview_token"],
                "selection_sha256": dry_body["selection_sha256"],
                "min_supported_version_code": 400,
                "reason": "Retiring legacy Android builds",
                "step_up_password": ADMIN1_PASS,
            },
        )
        assert commit.status_code == 200
        assert commit.json()["revoked_sessions_count"] >= 1

        # GDPR export
        export_resp = client.get("/api/admin/iam/users/iam-std-1/gdpr-export", headers=actors["admin1"])
        assert export_resp.status_code == 200
        assert "alice.secret@example.org" not in export_resp.text

        # Incident lockdown on admin2 recommends vault rotation
        lock_resp = client.post(
            "/api/admin/iam/users/iam-admin-2/incident-lockdown",
            headers=actors["admin1"],
            json={"reason": "Compromised laptop reported", "step_up_password": ADMIN1_PASS},
        )
        assert lock_resp.status_code == 200
        assert lock_resp.json()["vault_rotation_recommended"] is True

        # GDPR tombstone erasure preserves zk_audit_ledger chain integrity
        erase_resp = client.post(
            "/api/admin/iam/users/iam-std-1/gdpr-erase",
            headers=actors["admin1"],
            json={
                "reason": "Verified GDPR Art 17 request",
                "confirm_tombstone": True,
                "step_up_password": ADMIN1_PASS,
            },
        )
        assert erase_resp.status_code == 200
        assert erase_resp.json()["status"] == "tombstoned"
        assert erase_resp.json()["details"]["ledger_chain_preserved"] is True

        async def _verify_tombstone_and_ledger() -> None:
            async with db_module.async_session_factory() as s:
                user = (await s.execute(select(User).where(User.id == "iam-std-1"))).scalar_one()
                assert user.account_status == "DELETED_TOMBSTONE"
                assert user.email.endswith("@deleted.invalid")
                assert user.hashed_password is None
                assert user.is_active is False

                ledger_check = await ZkAuditLedgerService.verify_database_chain(s)
                assert ledger_check.valid is True, ledger_check.reason
                assert ledger_check.total_entries >= 4

                # Confirm no raw PII leaked into zk_audit_ledger
                rows = (await s.execute(select(ZkAuditLedgerEntry))).scalars().all()
                for row in rows:
                    assert "alice.secret@example.org" not in str(row.payload_json)
                    assert "192.168.10.20" not in str(row.payload_json)

        asyncio.run(_verify_tombstone_and_ledger())
    finally:
        _dispose_sqlite_db()


def test_alembic_0004_upgrade_idempotent_and_downgrade(tmp_path: Path) -> None:
    db_file = tmp_path / "alembic_0004.db"
    sync_url = f"sqlite:///{db_file}"
    repo_root = Path(__file__).resolve().parents[1]
    cfg = Config(str(repo_root / "alembic.ini"))
    cfg.set_main_option("script_location", str(repo_root / "alembic"))
    cfg.set_main_option("sqlalchemy.url", sync_url)

    engine = create_engine(sync_url)
    try:
        with engine.begin() as conn:
            cfg.attributes["connection"] = conn
            command.upgrade(cfg, "0003_vault_telemetry_and_slot_aliases")
            # Seed legacy users before 0004
            conn.execute(
                text(
                    "INSERT INTO users (id, username, email, role, is_active, is_approved) "
                    "VALUES ('u-susp', 'legacy_susp', 'susp@omnis.local', 'STANDARD_USER', 0, 1)"
                )
            )
            conn.execute(
                text(
                    "INSERT INTO users (id, username, email, role, is_active, is_approved) "
                    "VALUES ('u-pend', 'legacy_pend', 'pend@omnis.local', 'STANDARD_USER', 1, 0)"
                )
            )

            command.upgrade(cfg, "0004_iam_users_sessions_quotas")
            # Re-stamp to 0003 without dropping tables to verify idempotent re-execution of upgrade()
            command.stamp(cfg, "0003_vault_telemetry_and_slot_aliases")
            command.upgrade(cfg, "0004_iam_users_sessions_quotas")

            insp = inspect(conn)
            tables = set(insp.get_table_names())
            for expected in (
                "user_sessions",
                "user_quota_policies",
                "user_quota_usage_daily",
                "iam_approval_requests",
                "user_security_notes",
                "user_consent_records",
            ):
                assert expected in tables

            susp_status = conn.execute(
                text("SELECT account_status FROM users WHERE id = 'u-susp'")
            ).scalar_one()
            pend_status = conn.execute(
                text("SELECT account_status FROM users WHERE id = 'u-pend'")
            ).scalar_one()
            assert susp_status == "SUSPENDED"
            assert pend_status == "PENDING_VERIFICATION"

            # Downgrade cleanly back to 0003
            command.downgrade(cfg, "0003_vault_telemetry_and_slot_aliases")
            insp_after = inspect(conn)
            tables_after = set(insp_after.get_table_names())
            assert "user_sessions" not in tables_after
            assert "iam_approval_requests" not in tables_after
            user_cols_after = {c["name"] for c in insp_after.get_columns("users")}
            assert "account_status" not in user_cols_after
            assert "token_version" not in user_cols_after
    finally:
        engine.dispose()


def test_iam_security_hardening_regressions(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("OMNIS_SYNC_API_KEY", SYNC_KEY)
    _init_sqlite_db(tmp_path, "iam_hardening.db")
    try:
        client = TestClient(app)
        actors = _seed_users_and_login(client)

        # 1. X-Sync-Api-Key rejected on IAM endpoints (403)
        r_sync_hdr = client.get("/api/admin/iam/users", headers={"X-Sync-Api-Key": SYNC_KEY})
        assert r_sync_hdr.status_code == 403
        assert "M2M_API_KEY_FORBIDDEN" in r_sync_hdr.text

        # 2. Malformed tv claim & jti mismatch rejected with 401 on both paths
        bad_tv_tok = create_access_token({"sub": "iam_std1", "role": "STANDARD_USER", "tv": "not-an-int"})
        assert client.get("/api/user/profile", headers={"Authorization": f"Bearer {bad_tv_tok}"}).status_code == 401

        sessions = client.get("/api/admin/iam/users/iam-std-1/sessions", headers=actors["admin1"]).json()
        sid = sessions[0]["id"]
        forged_jti_tok = create_access_token(
            {"sub": "iam_std1", "role": "STANDARD_USER", "sid": sid, "tv": 1, "jti": "wrong-jti-value"}
        )
        assert client.get("/api/user/profile", headers={"Authorization": f"Bearer {forged_jti_tok}"}).status_code == 401

        async def _verify_guard_401(tok: str) -> None:
            async with db_module.async_session_factory() as s:
                with pytest.raises(HTTPException) as exc:
                    await verify_omnis_auth(authorization=f"Bearer {tok}", x_omnis_api_key=None, db=s)
                assert exc.value.status_code == 401

        asyncio.run(_verify_guard_401(bad_tv_tok))
        asyncio.run(_verify_guard_401(forged_jti_tok))

        # 3. rpm_limit == 0 blocks immediately with 429 and X-RateLimit-Limit: "0"
        r_zero_rpm = client.put(
            "/api/admin/iam/users/iam-std-1/quota",
            headers=actors["admin1"],
            json={"rpm_limit": 0, "reason": "Emergency throttling to zero", "step_up_password": ADMIN1_PASS},
        )
        assert r_zero_rpm.status_code == 200

        async def _check_zero_rpm() -> None:
            async with db_module.async_session_factory() as s:
                with pytest.raises(HTTPException) as exc:
                    await check_and_consume_persistent_quota(
                        s, user_id="iam-std-1", role="STANDARD_USER", estimated_tokens=10
                    )
                assert exc.value.status_code == 429
                assert (exc.value.headers or {}).get("X-RateLimit-Limit") == "0"
                assert (exc.value.headers or {}).get("X-RateLimit-Remaining") == "0"

        asyncio.run(_check_zero_rpm())

        # 4. Legacy approve-user synchronizes account_status == "ACTIVE"
        reg = client.post(
            "/api/auth/register",
            json={"username": "pending_reg", "email": "pending_reg@omnis.local", "password": "PendingStrongPass!2026"},
        )
        assert reg.status_code == 200
        assert (
            client.post("/api/admin/approve-user?target_email=pending_reg@omnis.local", headers=actors["admin1"]).status_code
            == 200
        )
        login_pending = client.post(
            "/api/auth/login",
            json={"username": "pending_reg", "password": "PendingStrongPass!2026"},
        )
        assert login_pending.status_code == 200
        pending_hdr = {"Authorization": f"Bearer {login_pending.json()['access_token']}"}

        # Self-service DELETE /api/user/account?confirm=true performs DELETED_TOMBSTONE
        del_self = client.delete("/api/user/account?confirm=true", headers=pending_hdr)
        assert del_self.status_code == 200
        assert del_self.json()["account_status"] == "DELETED_TOMBSTONE"

        # 5. Four-eyes approval required for erasing ADMIN_OPERATOR
        req_erase_admin = client.post(
            "/api/admin/iam/users/iam-admin-2/gdpr-erase",
            headers=actors["admin1"],
            json={
                "reason": "Offboarding admin operator via four-eyes",
                "confirm_tombstone": True,
                "step_up_password": ADMIN1_PASS,
            },
        )
        assert req_erase_admin.status_code == 200
        assert req_erase_admin.json()["approval_required"] is True
        erase_req_id = req_erase_admin.json()["approval_request_id"]
        assert erase_req_id is not None

        # Self-approval by requester blocked with 403
        assert (
            client.post(
                f"/api/admin/iam/approvals/{erase_req_id}/approve",
                headers=actors["admin1"],
                json={"decision_note": "Self approve attempt", "step_up_password": ADMIN1_PASS},
            ).status_code
            == 403
        )

        # Tombstone target cannot be mutated after erasure via gdpr-erase
        assert (
            client.post(
                "/api/admin/iam/users/iam-std-1/gdpr-erase",
                headers=actors["admin1"],
                json={"reason": "Tombstone user", "confirm_tombstone": True, "step_up_password": ADMIN1_PASS},
            ).status_code
            == 200
        )
        assert (
            client.post(
                "/api/admin/iam/users/iam-std-1/quota/reset-daily",
                headers=actors["admin1"],
                json={"reason": "Reset quota on tombstone should fail"},
            ).status_code
            == 409
        )
        assert (
            client.put(
                "/api/admin/iam/users/iam-std-1/scopes",
                headers=actors["admin1"],
                json={"capability_scopes": [], "reason": "Scopes on tombstone should fail"},
            ).status_code
            == 409
        )
    finally:
        _dispose_sqlite_db()

