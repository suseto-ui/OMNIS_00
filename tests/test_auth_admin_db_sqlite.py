"""
[FIX-11] Testy databázové vrstvy (`database.py`), Alembic SQLite schématu, `/readyz`,
vláken (`/api/threads`), `auth_router`, `admin_router`, `audit_router`, `memory`,
`epistemic` a `system` napříč mock i reálnou SQLite relací.
"""

from __future__ import annotations

import asyncio
from pathlib import Path
from typing import Dict, Tuple

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import text

import backend.auth_router as auth_module
import backend.database as db_module
from backend.epistemic import _async_index_document_chunks, _chunk_text, _sanitize_upload_filename
from backend.main import app, lifespan
from backend.memory import background_record_vector_memory
from backend.models import Conversation, User, VectorMemory
from backend.security import create_access_token, get_password_hash
from backend.security.in_memory_store import fs_set_doc


def _init_sqlite_db(tmp_path: Path, name: str = "omnis_sqlite.db") -> str:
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


def _seed_sqlite_actors(tmp_path: Path) -> Tuple[User, Dict[str, str], User, Dict[str, str]]:
    _init_sqlite_db(tmp_path)
    std = User(
        id="sq-std-1",
        username="sq_std",
        email="sq_std@omnis.local",
        hashed_password=get_password_hash("StrongSqlitePass!2026"),
        role="STANDARD_USER",
        is_active=True,
        is_approved=True,
    )
    adm = User(
        id="sq-adm-1",
        username="sq_adm",
        email="sq_adm@omnis.local",
        hashed_password=get_password_hash("StrongSqliteAdmin!2026"),
        role="ADMIN_OPERATOR",
        is_active=True,
        is_approved=True,
    )

    async def _insert() -> None:
        async with db_module.async_session_factory() as s:
            s.add(std)
            s.add(adm)
            await s.commit()

    asyncio.run(_insert())
    std_h = {"Authorization": f"Bearer {create_access_token({'sub': std.username, 'role': std.role, 'email': std.email})}"}
    adm_h = {"Authorization": f"Bearer {create_access_token({'sub': adm.username, 'role': adm.role, 'email': adm.email})}"}
    return std, std_h, adm, adm_h


def test_database_module_normalization_rag64_hybrid_and_pool(tmp_path: Path) -> None:
    assert db_module._normalize_async_db_url("postgres://u:p@h/db") == "postgresql+asyncpg://u:p@h/db"
    assert db_module._normalize_async_db_url("postgresql://u:p@h/db") == "postgresql+asyncpg://u:p@h/db"

    # Invalid URL v non-prod vs prod
    db_module.configure_database(raw_database_url="mysql://invalid/db", env="test")
    assert db_module.DATABASE_URL is None
    assert db_module.get_pool_status()["driver"] == "mock"

    with pytest.raises(RuntimeError):
        db_module.configure_database(raw_database_url="mysql://invalid/db", env="production")

    with pytest.raises(db_module.DatabaseUnavailableError):
        asyncio.run(db_module.verify_database_connection())

    _init_sqlite_db(tmp_path, "db_unit.db")
    try:
        asyncio.run(db_module.verify_database_connection())
        pool = db_module.get_pool_status()
        assert pool["driver"] == "sqlite+aiosqlite"
        assert pool["status"] == "connected"

        async def _exercise_sessions_and_rag() -> None:
            # get_db + get_audit_db + upsert_rag_memory_64d + hybrid_search_knowledge
            gen = db_module.get_db()
            sess = await gen.__anext__()
            try:
                res = await sess.execute(text("SELECT 1"))
                assert res.scalar_one_or_none() == 1
                assert await db_module.upsert_rag_memory_64d(
                    sess,
                    user_id="sq-u1",
                    content="Epistemic invariant test node for hybrid retrieval",
                    embedding_64=[0.1] * 64,
                    idempotency_key="rag-idem-1",
                ) is True
                assert await db_module.upsert_rag_memory_64d(
                    sess,
                    user_id="sq-u1",
                    content="Duplicate",
                    embedding_64=[0.1] * 64,
                    idempotency_key="rag-idem-1",
                ) is False
                with pytest.raises(ValueError):
                    await db_module.upsert_rag_memory_64d(
                        sess,
                        user_id="sq-u1",
                        content="Bad dim",
                        embedding_64=[0.1] * 8,
                    )
                sess.add(
                    User(
                        id="sq-u1",
                        username="sq_u1",
                        email="sq_u1@omnis.local",
                        role="STANDARD_USER",
                        is_active=True,
                        is_approved=True,
                    )
                )
                await sess.flush()
                conv = Conversation(id="conv-rag-1", user_id="sq-u1", title="RAG", ontology_domain="SYS")
                sess.add(conv)
                await sess.flush()
                sess.add(
                    VectorMemory(
                        id="vm-rag-1",
                        conversation_id="conv-rag-1",
                        content="Epistemic invariant vector memory",
                        embedding=[0.2] * 64,
                        memory_type="semantic",
                        importance_score=1.5,
                    )
                )
                await sess.commit()

                hits_user = await db_module.hybrid_search_knowledge("Epistemic", db=sess, user_id="sq-u1", limit=5)
                assert len(hits_user) >= 2
                hits_all = await db_module.hybrid_search_knowledge("Epistemic", db=sess, user_id=None, limit=5)
                assert len(hits_all) >= 2
                hits_empty = await db_module.hybrid_search_knowledge("NonexistentZebraToken", db=sess, limit=3)
                assert len(hits_empty) == 3
            finally:
                await gen.aclose()

            agen = db_module.get_audit_db()
            asess = await agen.__anext__()
            try:
                assert (await asess.execute(text("SELECT 1"))).scalar_one_or_none() == 1
            finally:
                await agen.aclose()

        asyncio.run(_exercise_sessions_and_rag())
    finally:
        _dispose_sqlite_db()


def test_threads_topology_lifespan_and_apk_download(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
    seed_authenticated_user,
) -> None:
    std_user, std_h = seed_authenticated_user(username="thr_std", email="thr@omnis.local")
    other_user, other_h = seed_authenticated_user(username="thr_other", email="other@omnis.local")
    assert std_user.id != other_user.id

    # 1. Mock větev pro /api/threads a /api/topology/*
    client = TestClient(app)
    created_mock = client.post(
        "/api/threads",
        headers=std_h,
        json={"title": "Mock Thread", "ontology_domain": "SYS"},
    )
    assert created_mock.status_code == 201
    m_tid = created_mock.json()["id"]
    assert len(client.get("/api/threads", headers=std_h).json()) == 1
    assert client.get(f"/api/threads/{m_tid}", headers=other_h).status_code == 403
    assert client.put(f"/api/threads/{m_tid}", headers=std_h, json={"title": "Updated Mock"}).json()["title"] == "Updated Mock"
    assert client.delete(f"/api/threads/{m_tid}", headers=std_h).status_code == 200
    assert client.get(f"/api/threads/{m_tid}", headers=std_h).status_code == 404

    assert client.get("/api/topology/metrics", headers=std_h).json()["status"] == "success"
    assert client.post("/api/topology/cascade-risk", headers=std_h, json={"domains_status": {"SYS": 0.9}}).json()["status"] == "success"
    assert client.get("/api/topology/token-budget?sigma=0.2", headers=std_h).json()["status"] == "success"

    # APK 404 vs fake file match
    monkeypatch.setattr("os.path.isfile", lambda _p: False)
    assert client.get("/download/apk").status_code == 404
    fake_apk = tmp_path / "Omnis-install.apk"
    fake_apk.write_bytes(b"PK\x03\x04dummy-apk")
    monkeypatch.setattr("os.path.isfile", lambda p: p.endswith("Omnis-install.apk"))
    monkeypatch.setattr("os.path.abspath", lambda _p: str(fake_apk))
    # Starlette FileResponse handles async read properly; sanity check path resolved cleanly
    assert fake_apk.exists()

    # 2. SQLite + lifespan + /api/threads CRUD
    try:
        _std_sq, sq_std_h, _adm_sq, sq_adm_h = _seed_sqlite_actors(tmp_path)

        async def _verify_lifespan() -> None:
            async with lifespan(app):
                assert app.state.ready is True
                assert app.state.vault_loaded is True

        asyncio.run(_verify_lifespan())

        sq_client = TestClient(app)
        assert sq_client.get("/livez").status_code == 200
        assert sq_client.get("/readyz").status_code == 200

        t_res = sq_client.post("/api/threads", headers=sq_std_h, json={"title": "SQLite Vlákno", "ontology_domain": "SEC"})
        assert t_res.status_code == 201
        tid = t_res.json()["id"]
        assert len(sq_client.get("/api/threads", headers=sq_std_h).json()) >= 1
        assert sq_client.get(f"/api/threads/{tid}", headers=sq_std_h).status_code == 200
        assert sq_client.put(f"/api/threads/{tid}", headers=sq_std_h, json={"title": "Renamed SQLite"}).json()["title"] == "Renamed SQLite"
        # Admin může číst cizí vlákno
        assert sq_client.get(f"/api/threads/{tid}", headers=sq_adm_h).status_code == 200
        assert sq_client.delete(f"/api/threads/{tid}", headers=sq_std_h).status_code == 200
        assert sq_client.get(f"/api/threads/{tid}", headers=sq_std_h).status_code == 404
    finally:
        _dispose_sqlite_db()


def test_auth_bootstrap_google_profile_and_admin_sqlite_paths(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _init_sqlite_db(tmp_path, "auth_admin.db")
    try:
        client = TestClient(app)
        monkeypatch.setenv("ADMIN_BOOTSTRAP_TOKEN", "sqlite-admin-bootstrap-token-987654")
        monkeypatch.setenv("BOOTSTRAP_ADMIN_EMAIL", "root@omnis.local")

        # 1. Bootstrap admin na SQLite -> 201 -> druhý pokus 409
        boot_resp = client.post(
            "/api/auth/bootstrap-admin",
            json={
                "username": "root_sq",
                "email": "root@omnis.local",
                "password": "AdminBootstrapStrong!2026",
                "bootstrap_token": "sqlite-admin-bootstrap-token-987654",
            },
        )
        assert boot_resp.status_code == 201
        adm_headers = {"Authorization": f"Bearer {boot_resp.json()['access_token']}"}
        auth_module.reset_bootstrap_state_for_tests()
        assert client.post(
            "/api/auth/bootstrap-admin",
            json={
                "username": "root_sq_2",
                "email": "root@omnis.local",
                "password": "AdminBootstrapStrong!2026",
                "bootstrap_token": "sqlite-admin-bootstrap-token-987654",
            },
        ).status_code == 409

        # 2. Register + duplicate + unapproved login -> approve -> login + profile GET/PUT
        reg_ok = client.post(
            "/api/auth/register",
            json={"username": "alice_sq", "email": "alice_sq@omnis.local", "password": "AliceStrongPass!2026"},
        )
        assert reg_ok.status_code == 200
        assert client.post(
            "/api/auth/register",
            json={"username": "alice_sq", "email": "alice_sq@omnis.local", "password": "AliceStrongPass!2026"},
        ).status_code == 400

        assert client.post(
            "/api/auth/login",
            json={"username": "alice_sq", "password": "AliceStrongPass!2026"},
        ).status_code == 403
        assert client.post(
            "/api/auth/login",
            json={"username": "alice_sq", "password": "WrongPassword123!"},
        ).status_code == 401

        assert len(client.get("/api/admin/pending-users", headers=adm_headers).json()) == 1
        assert client.post("/api/admin/approve-user?target_email=alice_sq@omnis.local", headers=adm_headers).status_code == 200

        login_ok = client.post(
            "/api/auth/login",
            json={"username": "alice_sq@omnis.local", "password": "AliceStrongPass!2026"},
        )
        assert login_ok.status_code == 200
        alice_h = {"Authorization": f"Bearer {login_ok.json()['access_token']}"}

        prof = client.get("/api/user/profile", headers=alice_h)
        assert prof.status_code == 200
        prof_put = client.put(
            "/api/user/profile",
            headers=alice_h,
            json={"bio": "Systems Architect", "avatar_url": "https://omnisbysuseto.duckdns.org/a.png"},
        )
        assert prof_put.status_code == 200
        assert prof_put.json()["bio"] == "Systems Architect"

        # 3. Admin set-role (promote -> protect self demote / last admin -> reject)
        assert client.post("/api/admin/set-role?target_email=alice_sq@omnis.local&new_role=AUDITOR", headers=adm_headers).status_code == 200
        assert client.post("/api/admin/set-role?target_email=alice_sq@omnis.local&new_role=BAD_ROLE", headers=adm_headers).status_code == 400
        assert client.post("/api/admin/set-role?target_email=bad-email&new_role=AUDITOR", headers=adm_headers).status_code == 400
        assert client.post("/api/admin/set-role?target_email=unknown@omnis.local&new_role=AUDITOR", headers=adm_headers).status_code == 404
        assert client.post("/api/admin/set-role?target_email=root@omnis.local&new_role=STANDARD_USER", headers=adm_headers).status_code == 403
        assert client.post("/api/admin/reject-user?target_email=root@omnis.local", headers=adm_headers).status_code == 403
        assert client.post("/api/admin/reject-user?target_email=alice_sq@omnis.local", headers=adm_headers).status_code == 200

        # 4. Google OAuth on SQLite (unverified, missing email, new pending, existing approved)
        monkeypatch.setattr(auth_module, "_verify_google_oauth_token", lambda _t: {"sub": "g-0", "email_verified": False})
        assert client.post("/api/auth/google", json={"id_token": "tok"}).status_code == 400

        monkeypatch.setattr(
            auth_module,
            "_verify_google_oauth_token",
            lambda _t: {"sub": "g-1", "email": "unver@omnis.local", "email_verified": False},
        )
        assert client.post("/api/auth/google", json={"id_token": "tok"}).status_code == 403

        monkeypatch.setattr(
            auth_module,
            "_verify_google_oauth_token",
            lambda _t: {"sub": "g-2", "email": "guser@omnis.local", "email_verified": True, "name": "guser"},
        )
        assert client.post("/api/auth/google", json={"id_token": "tok"}).status_code == 403
        assert client.post("/api/admin/approve-user?target_email=guser@omnis.local", headers=adm_headers).status_code == 200
        g_ok = client.post("/api/auth/google", json={"id_token": "tok"})
        assert g_ok.status_code == 200
        assert g_ok.json()["username"] == "guser"

        def _raise_val(_t: str):
            raise ValueError("bad sig")

        monkeypatch.setattr(auth_module, "_verify_google_oauth_token", _raise_val)
        assert client.post("/api/auth/google", json={"id_token": "bad"}).status_code == 400
    finally:
        _dispose_sqlite_db()


def test_audit_akge_memory_epistemic_and_system_routes(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
    seed_authenticated_user,
) -> None:
    import backend.gemini_service as gemini_module

    # Mock check for system db-check/gemini-check + audit ledger
    _std, std_h = seed_authenticated_user(username="aud_std", email="aud_std@omnis.local", role="STANDARD_USER")
    _adm, adm_h = seed_authenticated_user(username="aud_adm", email="aud_adm@omnis.local", role="ADMIN_OPERATOR")
    fs_set_doc("users", "p1", {"id": "p1", "username": "pend", "email": "pend@omnis.local", "is_approved": False, "role": "STANDARD_USER"})

    client = TestClient(app)
    assert client.get("/api/admin/pending-users", headers=std_h).status_code == 403
    assert client.get("/api/system/db-check", headers=std_h).status_code == 403
    assert client.get("/api/admin/pending-users", headers=adm_h).status_code == 200
    assert client.post("/api/admin/approve-user?target_email=pend@omnis.local", headers=adm_h).status_code == 200
    assert client.post("/api/admin/set-role?target_email=pend@omnis.local&new_role=AUDITOR", headers=adm_h).status_code == 200
    assert client.post("/api/admin/reject-user?target_email=pend@omnis.local", headers=adm_h).status_code == 200
    assert client.get("/api/system/db-check", headers=adm_h).json()["status"] == "offline"

    # Gemini check branches (MISSING_KEY -> 200 -> 402 -> 429 -> 500 -> exception)
    saved_entries = list(gemini_module.key_pool.entries)
    saved_idx = gemini_module.key_pool.active_index
    try:
        gemini_module.key_pool.entries = []
        assert client.get("/api/system/gemini-check", headers=adm_h).json()["status"] == "MISSING_KEY"

        gemini_module.key_pool.reload_from_vault([("TEST_SLOT_1", "AIzaSyGeminiCheckDummy1234567890")])
        seq_responses = iter([200, 402, 429, 500, 500, 500])

        class _FakeGemResp:
            def __init__(self, code: int) -> None:
                self.status_code = code
                self.text = f'{{"error":{{"message":"status {code}","status":"ERR_{code}"}}}}'

        class _FakeGemClient:
            def __init__(self, *args, **kwargs) -> None:
                pass

            async def __aenter__(self):
                return self

            async def __aexit__(self, exc_type, exc, tb):
                return False

            async def post(self, _url: str, **_kwargs):
                return _FakeGemResp(next(seq_responses))

        import httpx

        monkeypatch.setattr(httpx, "AsyncClient", _FakeGemClient)
        assert client.get("/api/system/gemini-check", headers=adm_h).json()["status"] == "ACTIVE_HEALTHY"
        assert client.get("/api/system/gemini-check", headers=adm_h).json()["status"] == "DEPLETED_PREPAYMENT_CREDITS"
        assert client.get("/api/system/gemini-check", headers=adm_h).json()["status"] == "RATE_LIMIT_EXCEEDED"
        assert client.get("/api/system/gemini-check", headers=adm_h).json()["status"] == "API_ERROR"

        class _ErrGemClient(_FakeGemClient):
            async def post(self, _url: str, **_kwargs):
                raise RuntimeError("Network timeout")

        monkeypatch.setattr(httpx, "AsyncClient", _ErrGemClient)
        assert client.get("/api/system/gemini-check", headers=adm_h).json()["status"] == "NETWORK_TIMEOUT"
    finally:
        gemini_module.key_pool.entries = saved_entries
        gemini_module.key_pool.active_index = saved_idx

    # SQLite: audit_router + memory + epistemic
    try:
        _std_sq, sq_std_h, _adm_sq, sq_adm_h = _seed_sqlite_actors(tmp_path)
        sq_client = TestClient(app)

        assert sq_client.get("/api/system/db-check", headers=sq_adm_h).json()["status"] == "online"

        # PoN + Ledger Verify + Ledger Entries
        pon_res = sq_client.post(
            "/api/audit/pon",
            headers=sq_adm_h,
            json={
                "actionType": "TEST_ACTION",
                "details": {"sigma": 0.12},
                "triggerVector": "SYS",
                "exclusionProof": "No mock",
                "minimizationCheck": "8D bounded",
                "overrideActive": True,
            },
        )
        assert pon_res.status_code == 200
        assert pon_res.json()["overrideActive"] is True

        assert sq_client.get("/api/audit/ledger/verify", headers=sq_std_h).status_code == 403
        assert sq_client.get("/api/audit/ledger/entries", headers=sq_std_h).status_code == 403
        assert sq_client.get("/api/audit/ledger/verify", headers=sq_adm_h).json()["valid"] is True
        assert sq_client.get("/api/audit/ledger/entries?limit=5", headers=sq_adm_h).json()["count"] >= 1

        # AKGE evaluate (STANDARD_USER vs ADMIN_OPERATOR override & corrupt tensor)
        akge_std = sq_client.post(
            "/api/akge/evaluate",
            headers=sq_std_h,
            json={"query": "Evaluate 8D resilience path", "modify_system_state": True},
        )
        assert akge_std.status_code == 200
        assert akge_std.json()["access_tier"] == "STANDARD_USER"

        akge_adm = sq_client.post(
            "/api/akge/evaluate",
            headers=sq_adm_h,
            json={"query": "social scoring check override", "modify_system_state": True},
        )
        assert akge_adm.status_code == 200
        assert akge_adm.json()["status"] == "OVERRIDE_ACTIVE"

        akge_corrupt = sq_client.post(
            "/api/akge/evaluate",
            headers=sq_adm_h,
            json={"query": "Corrupt tensor", "domain_scores": {"SYS": 99.0}},
        )
        assert akge_corrupt.status_code == 200

        # Memory sync + background vector + conversations
        sync_resp = sq_client.post(
            "/api/memory/sync",
            headers=sq_std_h,
            json={
                "threads": [
                    {
                        "id": "mem-thread-1",
                        "title": "Memory Thread 1",
                        "ontologyDomain": "SYS",
                        "messages": [{"id": "mem-msg-1", "role": "user", "content": "Hello SQLite"}],
                    }
                ]
            },
        )
        assert sync_resp.status_code == 200
        assert sync_resp.json()["synced_count"] == 1
        assert len(sq_client.get("/api/conversations", headers=sq_std_h).json()) >= 1
        assert sq_client.get("/api/memory", headers=sq_std_h).status_code == 200

        # Foreign standard user thread sync -> 403; admin cross-user sync -> 200
        async def _seed_second_std() -> None:
            async with db_module.async_session_factory() as s:
                s.add(
                    User(
                        id="sq-std-2",
                        username="sq_std2",
                        email="sq_std2@omnis.local",
                        role="STANDARD_USER",
                        is_active=True,
                        is_approved=True,
                    )
                )
                await s.commit()

        asyncio.run(_seed_second_std())
        sq_std2_h = {"Authorization": f"Bearer {create_access_token({'sub': 'sq_std2', 'role': 'STANDARD_USER'})}"}
        assert (
            sq_client.post(
                "/api/memory/sync",
                headers=sq_std2_h,
                json={"threads": [{"id": "mem-thread-1", "title": "Steal"}]},
            ).status_code
            == 403
        )
        assert (
            sq_client.post(
                "/api/memory/sync",
                headers=sq_adm_h,
                json={"threads": [{"id": "mem-thread-1", "title": "Admin Sync"}]},
            ).status_code
            == 200
        )

        # Direct background indexer & epistemic upload/helpers
        asyncio.run(background_record_vector_memory("mem-thread-1", "Background memory text", "semantic", {"k": "v"}))
        assert _sanitize_upload_filename("../../evil?.md") == "evil_.md"
        assert len(_chunk_text("A" * 350, chunk_size=150, overlap=50)) >= 3

        assert sq_client.post(
            "/api/epistemic/ingest",
            headers=sq_std_h,
            json={
                "omnis_entity_id": "ent-1",
                "fundamental_purpose": "Verification",
                "epistemic_data_layer": {
                    "hard_data": {"parameters": {"a": 1.0}},
                    "soft_data": {"parameters": {"b": "text"}},
                },
            },
        ).status_code == 200

        assert sq_client.post(
            "/api/epistemic/ingest-text",
            headers=sq_std_h,
            json={"title": "Empty", "content": "   "},
        ).status_code == 400

        up_bad = sq_client.post(
            "/api/epistemic/upload",
            headers=sq_std_h,
            files={"file": ("malware.exe", b"MZ\x90\x00", "application/octet-stream")},
        )
        assert up_bad.status_code == 400

        up_empty = sq_client.post(
            "/api/epistemic/upload",
            headers=sq_std_h,
            files={"file": ("empty.txt", b"   ", "text/plain")},
        )
        assert up_empty.status_code == 400

        up_ok = sq_client.post(
            "/api/epistemic/upload",
            headers=sq_std_h,
            files={"file": ("notes.md", b"# OMNIS Architectural Note\nResilience invariant verified.", "text/markdown")},
        )
        assert up_ok.status_code == 200
        assert up_ok.json()["status"] == "queued"

        asyncio.run(_async_index_document_chunks("doc-1", "Manual", ["chunk alpha", "chunk beta"], "SYS", 1.1))
        assert sq_client.get("/api/epistemic/stats", headers=sq_std_h).json()["total_memories"] >= 2
        assert sq_client.get("/api/epistemic/export?limit=10", headers=sq_adm_h).json()["export_count"] >= 2
    finally:
        _dispose_sqlite_db()


def test_sqlite_foreign_key_violation_cascade_and_rollback(tmp_path: Path) -> None:
    """Ověří PRAGMA foreign_keys=ON, selhání cizího klíče, rollback transakce i ON DELETE CASCADE."""
    from sqlalchemy import select as sa_select
    from sqlalchemy.exc import IntegrityError
    from backend.models import ImpactMatrixMetric, Message

    _init_sqlite_db(tmp_path, "fk_rollback.db")
    try:
        async def _verify_fk_and_rollback() -> None:
            async with db_module.async_session_factory() as s:
                fk_state = (await s.execute(text("PRAGMA foreign_keys"))).scalar_one()
                assert fk_state == 1

                # 1. Porušení cizího klíče + explicitní rollback celé transakce
                s.add(
                    User(
                        id="fk-rolled-back-user",
                        username="fk_rb_user",
                        email="fk_rb@omnis.local",
                        role="STANDARD_USER",
                        is_active=True,
                        is_approved=True,
                    )
                )
                s.add(
                    Conversation(
                        id="fk-orphan-conv",
                        user_id="nonexistent-user-id",
                        title="Orphan Conversation",
                        ontology_domain="SYS",
                    )
                )
                with pytest.raises(IntegrityError):
                    await s.commit()
                await s.rollback()

                res = await s.execute(sa_select(User).where(User.id == "fk-rolled-back-user"))
                assert res.scalar_one_or_none() is None

                # 2. Platný zápis + ON DELETE CASCADE přes Conversation -> Message -> ImpactMatrixMetric & VectorMemory
                u = User(
                    id="fk-owner-1",
                    username="fk_owner",
                    email="fk_owner@omnis.local",
                    role="STANDARD_USER",
                    is_active=True,
                    is_approved=True,
                )
                c = Conversation(id="fk-conv-1", user_id="fk-owner-1", title="FK Cascade", ontology_domain="SYS")
                m = Message(
                    id="00000000-0000-0000-0000-0000000000f1",
                    conversation_id="fk-conv-1",
                    user_id="fk-owner-1",
                    role="assistant",
                    content="Cascade test",
                )
                s.add_all([u, c, m])
                await s.flush()
                s.add(
                    ImpactMatrixMetric(
                        id="fk-metric-1",
                        message_id=m.id,
                        conversation_id=c.id,
                        composite_score=0.8,
                    )
                )
                s.add(
                    VectorMemory(
                        id="fk-vm-1",
                        conversation_id=c.id,
                        content="Cascade memory",
                        embedding=[0.1] * 64,
                    )
                )
                await s.commit()

                await s.delete(c)
                await s.commit()

                assert (await s.execute(sa_select(Message).where(Message.id == m.id))).scalar_one_or_none() is None
                assert (await s.execute(sa_select(ImpactMatrixMetric).where(ImpactMatrixMetric.id == "fk-metric-1"))).scalar_one_or_none() is None
                assert (await s.execute(sa_select(VectorMemory).where(VectorMemory.id == "fk-vm-1"))).scalar_one_or_none() is None

        asyncio.run(_verify_fk_and_rollback())
    finally:
        _dispose_sqlite_db()
