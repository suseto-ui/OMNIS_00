"""Regression tests for LLM cascade exhaustion HTTP semantics, secret redaction,
unavailable model exclusion, and audit protection."""

from __future__ import annotations

import asyncio
import os
import unittest
from pathlib import Path
from unittest.mock import patch

from backend.app.llm_cascade import LLMCascadeRouter, _sanitize_error_snippet


REPO_ROOT = Path(__file__).resolve().parent.parent


class TestCascadeExhaustionRemediation(unittest.TestCase):
    def test_sanitize_error_snippet_redacts_keys_tokens_and_tracebacks(self) -> None:
        raw_gemini_key = "AIza" + ("A1b2C3d4" * 4)
        raw_aq_key = "AQ." + ("X9y8Z7w6" * 4)
        raw_groq_key = "gsk_" + ("q1w2e3r4" * 4)
        raw_or_key = "sk-or-v1-" + ("m1n2b3v4" * 4)
        raw_master = "super-secret-master-key-xyz"

        msg = (
            f"Upstream failed key={raw_gemini_key} {raw_aq_key} {raw_groq_key} "
            f"{raw_or_key} Bearer eyJhbGciOiJIUzI1NiJ9.abcdef {raw_master}\n"
            "Traceback (most recent call last):\n"
            '  File "secret.py", line 10, in boom'
        )
        with patch.dict(os.environ, {"VAULT_MASTER_KEY": raw_master}):
            cleaned = _sanitize_error_snippet(msg)

        for secret in (raw_gemini_key, raw_aq_key, raw_groq_key, raw_or_key, raw_master, "Traceback"):
            self.assertNotIn(secret, cleaned)
        self.assertIn("[REDACTED_KEY]", cleaned)

    def test_unavailable_model_excluded_from_execution_plan_and_restored_on_override(self) -> None:
        router = LLMCascadeRouter()
        router.set_model_availability("gemini", "gemini-3.8-flash", False, reason="not_found")
        plan = router._build_diverse_execution_plan(
            active_mode="all",
            target_model="gemini-3.5-flash-lite",
            preferred_provider="gemini",
        )
        self.assertNotIn(("gemini", "gemini-3.8-flash"), plan)
        self.assertIn(("gemini", "gemini-3.5-flash-lite"), plan)

        # Manual Admin override re-enables the model
        router.set_model_availability("gemini", "gemini-3.8-flash", True, reason=None)
        restored_plan = router._build_diverse_execution_plan(
            active_mode="all",
            target_model="gemini-3.5-flash-lite",
            preferred_provider="gemini",
        )
        self.assertIn(("gemini", "gemini-3.8-flash"), restored_plan)

    def test_tier_attempts_expose_tier_alias_and_semantic_error_codes(self) -> None:
        router = LLMCascadeRouter()
        router.groq_key = "gsk_" + "x" * 24
        router.openrouter_key = ""
        router.gemini_entries = []
        router.gemini_key = ""

        async def _fake_rate_limit(**_kwargs):
            return None, {"status_code": 429, "detail": "Rate limit exceeded", "retry_after_seconds": 12.0}

        with patch.object(router, "_invoke_slot_with_recovery", side_effect=_fake_rate_limit):
            res = asyncio.run(
                router.generate_completion(
                    [{"role": "user", "content": "ping"}],
                    override_mode="groq",
                )
            )

        self.assertEqual(res["status"], "fallback")
        self.assertEqual(res["error_code"], "RATE_LIMITED")
        self.assertEqual(res["retry_after_seconds"], 12.0)
        self.assertTrue(res["tier_attempts"])
        attempt = res["tier_attempts"][0]
        self.assertEqual(attempt["tier"], 1)
        self.assertEqual(attempt["tier_index"], 1)
        self.assertEqual(attempt["http_status"], 429)
        self.assertEqual(attempt["error_code"], "HTTP_429")
        self.assertIn("slot_alias", attempt)
        self.assertIn("latency_ms", attempt)
        self.assertIn("error_detail", attempt)

    def test_backend_routes_guard_audit_and_map_fallback_http_statuses(self) -> None:
        main_src = (REPO_ROOT / "backend" / "main.py").read_text(encoding="utf-8")
        self.assertIn("is_fallback = is_dict and result.get(\"status\") == \"fallback\"", main_src)
        self.assertIn("if not is_fallback:", main_src)
        self.assertIn("status.HTTP_429_TOO_MANY_REQUESTS", main_src)
        self.assertIn("status.HTTP_504_GATEWAY_TIMEOUT", main_src)
        self.assertIn("status.HTTP_503_SERVICE_UNAVAILABLE", main_src)
        self.assertIn("resp_headers[\"Retry-After\"]", main_src)

        rc_src = (REPO_ROOT / "backend" / "remote_config_router.py").read_text(encoding="utf-8")
        self.assertIn("status.HTTP_429_TOO_MANY_REQUESTS", rc_src)
        self.assertIn("status.HTTP_504_GATEWAY_TIMEOUT", rc_src)
        self.assertIn("headers[\"Retry-After\"]", rc_src)

        v3_src = (REPO_ROOT / "backend" / "routers" / "omnis_v3.py").read_text(encoding="utf-8")
        self.assertIn("status.HTTP_429_TOO_MANY_REQUESTS", v3_src)
        self.assertIn("status.HTTP_504_GATEWAY_TIMEOUT", v3_src)
        self.assertIn("\"tier_attempts\": tier_attempts", v3_src)

        vault_src = (REPO_ROOT / "backend" / "vault_config_service.py").read_text(encoding="utf-8")
        self.assertIn("sync_unavailable_models(models_out)", vault_src)
        self.assertIn("set_model_availability(", vault_src)


if __name__ == "__main__":
    unittest.main()
