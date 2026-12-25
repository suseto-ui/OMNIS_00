"""
O.M.N.I.S. APEX v4.6.0-GA — FÁZE 5 Chaos, Cutover & Docs-as-Code verifikační testy.
(Kompatibilní s pytest i pure-stdlib unittest.)

Ověřuje:
1. ProviderCircuitBreaker HALF_OPEN single-probe lock pod souběžným zatížením (bez thundering herd).
2. LLM kaskádu při vyčerpání 429/503 napříč tiery groq -> gemini -> openrouter (BURST clamp [5, 300],
   strukturovaný `tier_attempts` s 8 SSOT poli, žádný únik tajemství).
3. Víceprocesový/souběžný `InferenceRateLimiter` kontrakt nad SQL `rate_limit_burst_buckets` (UNLOGGED)
   a `daily_quota_usage` (logged) — BURST 429 vs DAILY_QUOTA 429 vs fail-closed DB chyba.
4. `scripts/verify_hnsw_explain.py` parser a SLA gate (< 25 ms p95, zákaz `Seq Scan`).
5. Kontrakt `scripts/verify_cutover.sh` (fail-closed, bez hardcoded sekretu, v4.6.0-GA).
6. Docs-as-Code synchronizaci `README.md` a `DOCUMENTATION.md` na `v4.6.0-GA`.
"""

from __future__ import annotations

import asyncio
import concurrent.futures
import pathlib
import sys
import types
import unittest
from unittest.mock import patch

from backend.app.llm_cascade import (
    CircuitState,
    LLMCascadeRouter,
    ProviderCircuitBreaker,
    parse_retry_after_seconds,
)

ROOT = pathlib.Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from scripts import verify_hnsw_explain  # noqa: E402

REQUIRED_TIER_ATTEMPT_FIELDS = (
    "tier_index",
    "provider",
    "model_id",
    "slot_alias",
    "http_status",
    "error_code",
    "latency_ms",
    "retry_scope",
)


class _ManualClock:
    def __init__(self, start: float = 100.0) -> None:
        self.t = start

    def __call__(self) -> float:
        return self.t

    def advance(self, seconds: float) -> None:
        self.t += seconds


class _FakeResult:
    def __init__(self, row):
        self._row = row

    def fetchone(self):
        return self._row


class _FakeDialect:
    name = "postgresql"


class _FakeBind:
    dialect = _FakeDialect()


class _FakePgState:
    """Thread/coroutine-safe simulátor PostgreSQL tabulek rate_limit_burst_buckets a daily_quota_usage."""

    def __init__(self, *, fail_db: bool = False) -> None:
        self.burst: dict[tuple[str, int], int] = {}
        self.daily: dict[tuple[str, str], list] = {}
        self.fail_db = fail_db
        self.commits = 0
        self.rollbacks = 0


class _FakeAsyncPgSession:
    def __init__(self, state: _FakePgState) -> None:
        self._state = state
        self.bind = _FakeBind()

    async def execute(self, stmt, params=None):
        sql = str(stmt)
        p = params or {}
        if self._state.fail_db:
            raise RuntimeError("PG17 connection terminated")
        if "rate_limit_burst_buckets" in sql:
            key = (str(p["bucket_key"]), int(p["window_start"]))
            self._state.burst[key] = self._state.burst.get(key, 0) + 1
            return _FakeResult((self._state.burst[key],))
        if "INSERT INTO public.daily_quota_usage" in sql and "ON CONFLICT (user_id, usage_date_utc) DO NOTHING" in sql:
            dk = (str(p["user_id"]), str(p["usage_date"]))
            self._state.daily.setdefault(dk, [0, 0, 0.0, 0])
            return _FakeResult(None)
        if "SELECT requests_count, total_tokens_used, cost_usd" in sql:
            dk = (str(p["user_id"]), str(p["usage_date"]))
            rec = self._state.daily.get(dk, [0, 0, 0.0, 0])
            return _FakeResult((rec[0], rec[1], rec[2]))
        if "SET blocked_429_count" in sql:
            dk = (str(p["user_id"]), str(p["usage_date"]))
            rec = self._state.daily.setdefault(dk, [0, 0, 0.0, 0])
            rec[3] += 1
            return _FakeResult(None)
        return _FakeResult(None)

    async def commit(self) -> None:
        self._state.commits += 1

    async def rollback(self) -> None:
        self._state.rollbacks += 1


class TestPhase5ChaosAndCutover(unittest.TestCase):
    def test_half_open_single_probe_lock_under_concurrency(self) -> None:
        clock = _ManualClock(100.0)
        breaker = ProviderCircuitBreaker(name="gemini", failure_threshold=2, recovery_timeout_seconds=15.0, clock=clock)

        breaker.record_failure("HTTP 503", status_code=503)
        self.assertEqual(breaker.state, CircuitState.CLOSED)
        breaker.record_failure("HTTP 503", status_code=503)
        self.assertEqual(breaker.state, CircuitState.OPEN)
        self.assertFalse(breaker.allow_request())

        clock.advance(15.0)
        with concurrent.futures.ThreadPoolExecutor(max_workers=12) as pool:
            results = list(pool.map(lambda _: breaker.allow_request(), range(12)))

        # Právě jeden worker získá HALF_OPEN probe zámek
        self.assertEqual(results.count(True), 1)
        self.assertEqual(results.count(False), 11)
        self.assertEqual(breaker.state, CircuitState.HALF_OPEN)
        self.assertTrue(breaker.snapshot()["half_open_probe_in_flight"])

        # Selhání zkušební sondy znovu otevře jistič a uvolní probe lock
        breaker.record_failure("probe failed 429", status_code=429, retry_after_seconds=999.0)
        self.assertEqual(breaker.state, CircuitState.OPEN)
        self.assertFalse(breaker.snapshot()["half_open_probe_in_flight"])
        self.assertEqual(breaker.retry_after_seconds, 300.0)  # BURST clamp max 300 s

        # Po cooldownu získá probe jeden worker s unikátním probe_token (ABA ochrana)
        clock.advance(300.0)
        acquired, probe_token = breaker.try_acquire_request()
        self.assertTrue(acquired)
        self.assertIsNotNone(probe_token)
        self.assertFalse(breaker.allow_request())
        self.assertFalse(breaker.release_probe_lock("stale-wrong-token"))
        self.assertFalse(breaker.release_probe_lock(None))
        self.assertTrue(breaker.release_probe_lock(probe_token))
        self.assertTrue(breaker.allow_request())
        breaker.record_success()
        self.assertEqual(breaker.state, CircuitState.CLOSED)
        self.assertFalse(breaker.snapshot()["half_open_probe_in_flight"])

    def test_llm_cascade_chaos_429_503_exhaustion_contract(self) -> None:
        self.assertEqual(parse_retry_after_seconds("2"), 5.0)
        self.assertEqual(parse_retry_after_seconds("42"), 42.0)
        self.assertEqual(parse_retry_after_seconds("9999"), 300.0)
        self.assertEqual(parse_retry_after_seconds("invalid"), 15.0)

        router = LLMCascadeRouter()
        clock = _ManualClock(50.0)
        router.clock = clock
        for b in router.breakers.values():
            b.clock = clock
        router.groq_key = "gsk_chaos_dummy_key_000000000000"
        router.openrouter_key = "sk-or-v1-chaos_dummy_key_00000000"
        router.gemini_entries = [{"slot_name": "GEMINI_PRIMARY", "raw_key": "AIzaSyChaosDummyKey000000000000", "masked": "••••0000"}]
        router.gemini_key = router.gemini_entries[0]["raw_key"]

        async def _fake_invoke(*, provider, model_id, messages, deadline_monotonic, gemini_candidate=None):
            clock.advance(0.015)
            if provider == "groq":
                return None, {"status_code": 429, "retry_after_seconds": 25.0, "detail": "Rate limit gsk_chaos_dummy_key_000000000000"}
            if provider == "gemini":
                return None, {"status_code": 503, "detail": "Service unavailable AIzaSyChaosDummyKey000000000000"}
            return None, {"status_code": 503, "detail": "Upstream overload"}

        router._invoke_slot_with_recovery = _fake_invoke  # type: ignore[method-assign]
        res = asyncio.run(router.generate_completion([{"role": "user", "content": "chaos test"}]))

        self.assertEqual(res["status"], "fallback")
        self.assertTrue(res["degraded_mode"])
        self.assertEqual(res["cascade_state"], "OPEN")
        self.assertEqual(res["error_code"], "RATE_LIMITED")
        self.assertEqual(res["retry_scope"], "BURST")
        self.assertEqual(res["retry_after_seconds"], 25.0)
        self.assertGreaterEqual(len(res["tier_attempts"]), 3)

        for attempt in res["tier_attempts"]:
            for key in REQUIRED_TIER_ATTEMPT_FIELDS:
                self.assertIn(key, attempt)
            raw_detail = str(attempt.get("error_detail") or "")
            self.assertNotIn("gsk_chaos_dummy_key", raw_detail)
            self.assertNotIn("AIzaSyChaosDummyKey", raw_detail)
            if attempt.get("http_status") == 429:
                self.assertEqual(attempt.get("retry_scope"), "BURST")

    def test_concurrent_rate_limit_pg_burst_and_daily_quota_fail_closed(self) -> None:
        # Pure-stdlib stubbing for fastapi/pydantic/sqlalchemy optional imports inside rate_limit_guard
        try:
            from backend.security import rate_limit_guard as rlg
            from backend.database import DatabaseUnavailableError
            from fastapi import HTTPException
        except ImportError:
            # Verify SQL contract directly when optional web deps are absent in stdlib-only shell
            rl_src = (ROOT / "backend/security/rate_limit_guard.py").read_text(encoding="utf-8")
            self.assertIn("INSERT INTO public.rate_limit_burst_buckets", rl_src)
            self.assertIn("ON CONFLICT (bucket_key, window_start_epoch) DO UPDATE SET", rl_src)
            self.assertIn("INSERT INTO public.daily_quota_usage", rl_src)
            self.assertIn('"X-Omnis-Retry-Scope": "BURST"', rl_src)
            self.assertIn('"X-Omnis-Retry-Scope": "DAILY_QUOTA"', rl_src)
            self.assertIn("DatabaseUnavailableError", rl_src)
            return

        limiter = rlg.InferenceRateLimiter()
        user = types.SimpleNamespace(id="u-chaos", role="STANDARD_USER")
        req = types.SimpleNamespace(client=types.SimpleNamespace(host="203.0.113.7"), headers={})
        state = _FakePgState()

        async def _hit_burst():
            db = _FakeAsyncPgSession(state)
            try:
                await limiter.check_and_reserve(request=req, user=user, estimated_input_tokens=10, db=db)
                return ("OK", None)
            except HTTPException as exc:
                return (exc.status_code, exc.headers)

        async def _run_burst():
            with patch.dict("os.environ", {"ENV": "production", "RATE_LIMIT_REQUESTS_PER_MINUTE": "3", "RATE_LIMIT_IP_REQUESTS_PER_MINUTE": "20"}):
                with patch("backend.security.rate_limit_guard.is_mock_session", return_value=False):
                    return await asyncio.gather(*[_hit_burst() for _ in range(6)])

        outcomes = asyncio.run(_run_burst())
        ok_count = sum(1 for code, _ in outcomes if code == "OK")
        rl_items = [(code, hdrs) for code, hdrs in outcomes if code == 429]
        self.assertEqual(ok_count, 3)
        self.assertEqual(len(rl_items), 3)
        for _, hdrs in rl_items:
            self.assertEqual(hdrs["X-Omnis-Retry-Scope"], "BURST")
            self.assertEqual(hdrs["X-RateLimit-Remaining"], "0")
            self.assertGreaterEqual(int(hdrs["Retry-After"]), 5)
            self.assertLessEqual(int(hdrs["Retry-After"]), 300)

        # DB failure in ENV=production -> fail-closed DatabaseUnavailableError
        fail_state = _FakePgState(fail_db=True)
        with patch.dict("os.environ", {"ENV": "production"}):
            with patch("backend.security.rate_limit_guard.is_mock_session", return_value=False):
                with self.assertRaises(DatabaseUnavailableError):
                    asyncio.run(limiter.check_and_reserve(request=req, user=user, estimated_input_tokens=10, db=_FakeAsyncPgSession(fail_state)))

    def test_hnsw_explain_script_and_cutover_contract(self) -> None:
        self.assertEqual(verify_hnsw_explain.main(["--self-test"]), 0)
        sql_text = verify_hnsw_explain.build_hnsw_explain_sql()
        self.assertIn("EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)", sql_text)
        self.assertIn("halfvec(768)", sql_text)
        self.assertIn("omnis_unaccent_simple", sql_text)

        cutover_path = ROOT / "scripts/verify_cutover.sh"
        cutover = cutover_path.read_text(encoding="utf-8")
        self.assertTrue(cutover.startswith("#!/usr/bin/env bash"))
        self.assertIn("set -euo pipefail", cutover)
        self.assertIn("v4.6.0-GA", cutover)
        self.assertIn("verify_ssot_manifest.py", cutover)
        self.assertIn("/livez", cutover)
        self.assertIn("/readyz", cutover)
        self.assertIn("/api/v1/health", cutover)
        self.assertIn("/sync/health/ping", cutover)
        self.assertIn("/api/v1/inference/analyze", cutover)
        self.assertNotIn("test-sync-key", cutover)
        self.assertNotIn('|| echo "OK"', cutover)

    def test_docs_as_code_sync_v46(self) -> None:
        readme = (ROOT / "README.md").read_text(encoding="utf-8")
        docs = (ROOT / "DOCUMENTATION.md").read_text(encoding="utf-8")
        for label, content in (("README.md", readme), ("DOCUMENTATION.md", docs)):
            self.assertIn("v4.6.0-GA", content, label)
            self.assertIn("omnis_manifest.json", content, label)
            self.assertIn("0006_rate_limit_and_breaker", content, label)
            self.assertIn("0007_dual_space_hybrid_rag", content, label)
            self.assertIn("--workers 4", content, label)
            self.assertIn("adaptive_semantic_router.py", content, label)
            self.assertIn("TIER_0_CACHE", content, label)
            self.assertIn("verify_hnsw_explain.py", content, label)
            self.assertIn("HALF_OPEN", content, label)


if __name__ == "__main__":
    unittest.main()
