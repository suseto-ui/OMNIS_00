"""
O.M.N.I.S. APEX v4.5.0 — Production Security, Database & Logic Unification Audit Suite
Validates:
1. Fail-closed database guards in ENV=production (DatabaseUnavailableError -> HTTP 503, no silent mock fallback).
2. Cross-stack unification of circuit breaker defaults (threshold=2, cooldown=15s) and v4.5.0 versions.
3. JWT security claims (iat, jti, iss, token_type) and auth brute-force rate limiting (HTTP 429 + Retry-After).
4. HTTPS production enforcement middleware, strict OWASP headers + Cache-Control: no-store.
5. Strict Pydantic extra="forbid" input validation and WebSocket header/subprotocol/active-user auth.
6. SQLite foreign key cascade and atomic transaction rollback integrity.
"""

from __future__ import annotations

import asyncio
import importlib.util
import os
import sqlite3
import unittest
import uuid
from contextlib import contextmanager
from datetime import timedelta
from pathlib import Path
from types import SimpleNamespace

from backend.app.llm_cascade import ProviderCircuitBreaker, parse_retry_after_seconds

HAS_FASTAPI = importlib.util.find_spec("fastapi") is not None
HAS_SQLALCHEMY = importlib.util.find_spec("sqlalchemy") is not None
HAS_PYDANTIC = importlib.util.find_spec("pydantic") is not None
HAS_JOSE = importlib.util.find_spec("jose") is not None
HAS_PASSLIB = importlib.util.find_spec("passlib") is not None


@contextmanager
def temporary_env(**overrides: str | None):
    previous = {k: os.environ.get(k) for k in overrides}
    try:
        for k, v in overrides.items():
            if v is None:
                os.environ.pop(k, None)
            else:
                os.environ[k] = v
        yield
    finally:
        for k, old_val in previous.items():
            if old_val is None:
                os.environ.pop(k, None)
            else:
                os.environ[k] = old_val


class TestUnifiedConstantsAndSqliteIntegrity(unittest.TestCase):
    def test_unified_circuit_breaker_constants(self):
        breaker = ProviderCircuitBreaker(name="gemini")
        self.assertEqual(breaker.failure_threshold, 2)
        self.assertEqual(breaker.recovery_timeout_seconds, 15.0)
        self.assertEqual(parse_retry_after_seconds(None), 15.0)
        self.assertEqual(parse_retry_after_seconds("2"), 5.0)
        self.assertEqual(parse_retry_after_seconds("900"), 300.0)

    @unittest.skipUnless(HAS_PYDANTIC, "pydantic required")
    def test_schema_versions_unified_to_4_5_0(self):
        from backend.schemas.base import (
            HealthCheckResponse,
            SyncMemoryRequest,
            SyncMessagesRequest,
            SyncTelemetryRequest,
        )

        self.assertEqual(SyncMessagesRequest().client_version, "4.5.0")
        self.assertEqual(SyncMemoryRequest().client_version, "4.5.0")
        self.assertEqual(SyncTelemetryRequest().client_version, "4.5.0")
        self.assertEqual(HealthCheckResponse(status="ok", database={}).version, "4.5.0")

    def test_sqlite_transaction_rollback_and_cascade_delete(self):
        conn = sqlite3.connect(":memory:")
        try:
            conn.execute("PRAGMA foreign_keys=ON;")
            conn.executescript(
                """
                CREATE TABLE conversations (id TEXT PRIMARY KEY, title TEXT NOT NULL);
                CREATE TABLE messages (
                    id TEXT PRIMARY KEY,
                    conversation_id TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
                    content TEXT NOT NULL
                );
                """
            )
            conn.isolation_level = None
            conn.execute("BEGIN;")
            try:
                conn.execute("INSERT INTO conversations (id, title) VALUES ('c-fail', 'Will Rollback')")
                conn.execute("INSERT INTO messages (id, conversation_id, content) VALUES ('m-fail', 'missing-conv', 'bad')")
                conn.execute("COMMIT;")
                self.fail("Expected IntegrityError")
            except sqlite3.IntegrityError:
                conn.execute("ROLLBACK;")

            self.assertIsNone(conn.execute("SELECT id FROM conversations WHERE id='c-fail'").fetchone())

            conn.execute("BEGIN;")
            conn.execute("INSERT INTO conversations (id, title) VALUES ('c-ok', 'Cascade')")
            conn.execute("INSERT INTO messages (id, conversation_id, content) VALUES ('m-ok', 'c-ok', 'hello')")
            conn.execute("COMMIT;")

            conn.execute("BEGIN;")
            conn.execute("DELETE FROM conversations WHERE id='c-ok'")
            conn.execute("COMMIT;")
            self.assertEqual(conn.execute("SELECT COUNT(*) FROM messages").fetchone()[0], 0)
        finally:
            conn.close()


@unittest.skipUnless(HAS_SQLALCHEMY, "SQLAlchemy required")
class TestFailClosedProductionDatabase(unittest.TestCase):
    def test_production_env_blocks_mock_sessions_and_empty_database_url(self):
        from backend.database import (
            DatabaseUnavailableError,
            SessionLocal,
            _MockSession,
            _NullSessionFactory,
            configure_database,
        )

        orig_env = os.environ.get("ENV")
        orig_db = os.environ.get("DATABASE_URL")
        try:
            with self.assertRaises(RuntimeError):
                configure_database(raw_database_url="", env="production")

            with temporary_env(ENV="production"):
                with self.assertRaises(DatabaseUnavailableError):
                    _MockSession()
                with self.assertRaises(DatabaseUnavailableError):
                    _NullSessionFactory()()
                with self.assertRaises(DatabaseUnavailableError):
                    SessionLocal()
        finally:
            configure_database(
                raw_database_url=orig_db or "",
                env=orig_env or "development",
            )

    def test_knowledge_synthesis_and_zk_ledger_fail_closed_in_production(self):
        from backend.database import DatabaseUnavailableError
        from backend.knowledge_synthesis import KnowledgeSynthesisEngine
        from backend.security.zk_ledger_service import ZkAuditLedgerService

        with temporary_env(ENV="production"):
            with self.assertRaises(DatabaseUnavailableError):
                asyncio.run(
                    KnowledgeSynthesisEngine.extract_and_persist_fragment_async(
                        None,
                        query="Audit",
                        answer="Valid high score synthesis payload",
                        matrix={"SYS": 0.9},
                        composite_score=0.92,
                        domain="SYSTEMS_INTELLIGENCE",
                    )
                )
            with self.assertRaises(DatabaseUnavailableError):
                asyncio.run(KnowledgeSynthesisEngine.get_relevant_nodes_async(None, "SYSTEMS_INTELLIGENCE"))
            with self.assertRaises(DatabaseUnavailableError):
                asyncio.run(
                    ZkAuditLedgerService.append_entry(
                        None,
                        user_id="u-prod",
                        query="Audit",
                        r_systemic=0.91,
                        tier="APPROVED",
                    )
                )


@unittest.skipUnless(HAS_JOSE and HAS_PASSLIB, "python-jose and passlib required")
class TestJwtHardeningClaims(unittest.TestCase):
    def test_jwt_contains_iat_jti_iss_token_type_and_rejects_mismatched_claims(self):
        from jose import jwt as jose_jwt
        from backend.security.auth_utils import (
            ALGORITHM,
            JWT_ISSUER,
            SECRET_KEY,
            create_access_token,
            decode_access_token,
        )

        token = create_access_token({"sub": "audit_user", "role": "STANDARD_USER"}, expires_delta=timedelta(minutes=5))
        decoded = decode_access_token(token)
        self.assertIsNotNone(decoded)
        assert decoded is not None
        self.assertEqual(decoded["sub"], "audit_user")
        self.assertEqual(decoded["iss"], JWT_ISSUER)
        self.assertEqual(decoded["token_type"], "access")
        self.assertIn("iat", decoded)
        self.assertIn("jti", decoded)

        wrong_type = jose_jwt.encode(
            {"sub": "audit_user", "iss": JWT_ISSUER, "token_type": "refresh"},
            SECRET_KEY,
            algorithm=ALGORITHM,
        )
        self.assertIsNone(decode_access_token(wrong_type))

        wrong_issuer = jose_jwt.encode(
            {"sub": "audit_user", "iss": "other-issuer", "token_type": "access"},
            SECRET_KEY,
            algorithm=ALGORITHM,
        )
        self.assertIsNone(decode_access_token(wrong_issuer))


@unittest.skipUnless(HAS_FASTAPI and HAS_SQLALCHEMY, "FastAPI and SQLAlchemy required")
class TestOwaspMiddlewareRateLimitSchemasAndWs(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        from fastapi.testclient import TestClient
        from backend.main import app

        cls.app = app
        cls.client = TestClient(app)

    def setUp(self):
        from backend.auth_router import reset_auth_rate_limiter_for_tests

        reset_auth_rate_limiter_for_tests()
        self.created_user_ids: list[str] = []

    def tearDown(self):
        from backend.auth_router import reset_auth_rate_limiter_for_tests
        from backend.security.in_memory_store import fs_delete_doc

        reset_auth_rate_limiter_for_tests()
        for uid in self.created_user_ids:
            fs_delete_doc("users", uid)

    def _seed_user(self, *, username: str, role: str = "STANDARD_USER", is_active: bool = True, is_approved: bool = True):
        from backend.security.auth_utils import create_access_token, get_password_hash
        from backend.security.in_memory_store import fs_set_doc

        uid = f"test-{uuid.uuid4().hex[:8]}"
        self.created_user_ids.append(uid)
        fs_set_doc(
            "users",
            uid,
            {
                "id": uid,
                "username": username,
                "email": f"{username}@omnis.test",
                "hashed_password": get_password_hash("StrongAuditPass123!"),
                "role": role,
                "is_active": is_active,
                "is_approved": is_approved,
            },
            merge=True,
        )
        token = create_access_token({"sub": username, "role": role})
        return uid, token

    def test_owasp_security_headers_and_no_store_on_auth_routes(self):
        livez = self.client.get("/livez")
        self.assertEqual(livez.status_code, 200)
        for header_name in (
            "Content-Security-Policy",
            "X-Content-Type-Options",
            "X-Frame-Options",
            "X-XSS-Protection",
            "Referrer-Policy",
            "Permissions-Policy",
            "Cross-Origin-Resource-Policy",
            "Cross-Origin-Opener-Policy",
        ):
            self.assertIn(header_name, livez.headers, f"Missing OWASP header: {header_name}")
        # M-12: HSTS is set exclusively at the Caddy TLS terminator to avoid duplicate headers.
        self.assertNotIn("Strict-Transport-Security", livez.headers)
        caddyfile = (Path(__file__).resolve().parents[2] / "Caddyfile").read_text(encoding="utf-8")
        self.assertIn("Strict-Transport-Security", caddyfile)
        self.assertEqual(livez.headers["X-Content-Type-Options"], "nosniff")
        self.assertEqual(livez.headers["X-Frame-Options"], "DENY")

        login_resp = self.client.post("/api/auth/login", json={"username": "nobody", "password": "wrong"})
        self.assertEqual(login_resp.headers.get("Cache-Control"), "no-store, max-age=0")
        self.assertEqual(login_resp.headers.get("Pragma"), "no-cache")

    def test_production_https_middleware_rejects_plain_http_non_loopback(self):
        with temporary_env(ENV="production"):
            plain = self.client.post(
                "/api/auth/login",
                json={"username": "", "password": ""},
                headers={"Host": "omnisbysuseto.duckdns.org"},
            )
            self.assertEqual(plain.status_code, 403)
            self.assertEqual(plain.json().get("detail"), "HTTPS is required in production.")
            self.assertEqual(plain.headers.get("X-Content-Type-Options"), "nosniff")
            self.assertEqual(plain.headers.get("Cache-Control"), "no-store, max-age=0")

            exempt_health = self.client.get("/livez", headers={"Host": "omnisbysuseto.duckdns.org"})
            self.assertEqual(exempt_health.status_code, 200)

            forwarded_https = self.client.post(
                "/api/auth/login",
                json={"username": "", "password": ""},
                headers={"Host": "omnisbysuseto.duckdns.org", "X-Forwarded-Proto": "https"},
            )
            self.assertNotEqual(forwarded_https.status_code, 403)

    def test_auth_login_rate_limiter_trips_429_with_retry_after(self):
        for idx in range(15):
            resp = self.client.post(
                "/api/auth/login",
                json={"username": f"brute_{idx}", "password": "wrong_password_123"},
                headers={"X-Forwarded-For": "198.51.100.42"},
            )
            self.assertEqual(resp.status_code, 401)

        throttled = self.client.post(
            "/api/auth/login",
            json={"username": "brute_16", "password": "wrong_password_123"},
            headers={"X-Forwarded-For": "198.51.100.42"},
        )
        self.assertEqual(throttled.status_code, 429)
        self.assertIn("Retry-After", throttled.headers)

    def test_strict_pydantic_models_forbid_extra_fields_and_invalid_statuses(self):
        _, token = self._seed_user(username=f"std_{uuid.uuid4().hex[:6]}", role="STANDARD_USER")
        headers = {"Authorization": f"Bearer {token}"}

        extra_field = self.client.post(
            "/api/topology/cascade-risk",
            headers=headers,
            json={"domains_status": {"SYS": "FAILED"}, "unexpected": "drop table"},
        )
        self.assertEqual(extra_field.status_code, 422)

        bad_status = self.client.post(
            "/api/topology/cascade-risk",
            headers=headers,
            json={"domains_status": {"SYS": "COMPROMISED"}},
        )
        self.assertEqual(bad_status.status_code, 422)

        valid_cascade = self.client.post(
            "/api/topology/cascade-risk",
            headers=headers,
            json={"domains_status": {"SYS": "FAILED", "ECON": "STABLE"}},
        )
        self.assertEqual(valid_cascade.status_code, 200)

        extra_estimate = self.client.post(
            "/api/dev/estimate-tokens",
            headers=headers,
            json={"query": "hello", "extra_param": 123},
        )
        self.assertEqual(extra_estimate.status_code, 422)

    def test_websocket_auth_headers_subprotocol_and_active_user_check(self):
        from starlette.websockets import WebSocketDisconnect
        from backend.dashboard_router import _extract_ws_token

        active_user = f"ws_ok_{uuid.uuid4().hex[:6]}"
        pending_user = f"ws_wait_{uuid.uuid4().hex[:6]}"
        _, active_token = self._seed_user(username=active_user, is_active=True, is_approved=True)
        _, pending_token = self._seed_user(username=pending_user, is_active=True, is_approved=False)

        with self.assertRaises(WebSocketDisconnect):
            with self.client.websocket_connect("/api/dashboard/ws/metrics"):
                pass

        with self.assertRaises(WebSocketDisconnect):
            with self.client.websocket_connect(
                "/api/dashboard/ws/metrics",
                headers={"Authorization": f"Bearer {pending_token}"},
            ):
                pass

        with self.client.websocket_connect(
            "/api/dashboard/ws/metrics",
            headers={"Authorization": f"Bearer {active_token}"},
        ) as ws_header:
            self.assertIsNotNone(ws_header)

        with self.client.websocket_connect(
            "/api/dashboard/ws/metrics",
            subprotocols=[f"bearer.{active_token}"],
        ) as ws_subproto:
            self.assertIsNotNone(ws_subproto)

        fake_ws = SimpleNamespace(
            headers={},
            query_params={"token": active_token},
        )
        with temporary_env(ENV="production"):
            tok, subp = _extract_ws_token(fake_ws)  # type: ignore[arg-type]
            self.assertEqual(tok, "")
            self.assertIsNone(subp)


if __name__ == "__main__":
    unittest.main()
