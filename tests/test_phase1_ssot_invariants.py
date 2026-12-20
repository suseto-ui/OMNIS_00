"""
Phase 1 Master Unification & SSOT Invariant Tests (v4.5.1-GA).
Ověřuje:
1. Kanonické SSOT datové kontrakty (CircuitBreakerState, VaultProvider, BillingTier, TopologyMetrics, VaultSnapshot).
2. Topologický invariant χ = β₀ − β₁ + β₂ (včetně odmítnutí nekonzistence), rezervu entropie (2,08 − S) a pásmo WARNING (1,90 ≤ S < 2,08).
3. Sjednocení regulatorních norem bran Gatekeeper G1–G6 a redakci API klíčů (AIza, AQ., sk-or-v1-).
4. GeminiKeyPool slot aliasy (GEMINI_API_KEY -> GEMINI_PRIMARY), akceptaci klíčů s prefixem AQ. a maskování pouze koncových 4 znaků.
5. LLMCascadeRouter strukturovaný výstup `tier_attempts`, atomický přechod jističe do OPEN při vyčerpání kaskády a error_code `PROVIDERS_UNAVAILABLE`.
6. Zdrojové SSOT kontrakty v `vault_config_service.py` a `remote_config_router.py`.
"""

from __future__ import annotations

import asyncio
import importlib.util
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def _load_module_direct(mod_name: str, rel_path: str):
    path = ROOT / rel_path
    spec = importlib.util.spec_from_file_location(mod_name, str(path))
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    sys.modules[mod_name] = mod
    spec.loader.exec_module(mod)
    return mod


_ssot = _load_module_direct("omnis_ssot_direct", "backend/schemas/ssot.py")
_topology = _load_module_direct("omnis_topology_direct", "backend/topology.py")

HAS_PYDANTIC = importlib.util.find_spec("pydantic") is not None
HAS_FASTAPI = importlib.util.find_spec("fastapi") is not None


class TestPhase1SsotContracts(unittest.TestCase):
    ROOT = ROOT

    def test_01_enums_and_slot_normalization_invariants(self) -> None:
        self.assertEqual([e.value for e in _ssot.CircuitBreakerState], ["CLOSED", "HALF_OPEN", "OPEN"])
        self.assertEqual(
            [e.value for e in _ssot.VaultProvider],
            ["GEMINI", "GROQ", "OPENROUTER", "SYNC", "OLLAMA_SELF_HOSTED"],
        )
        self.assertEqual([e.value for e in _ssot.VaultSelectionMode], ["AUTO_ROTATION", "MANUAL_OVERRIDE"])
        self.assertEqual([e.value for e in _ssot.BillingTier], ["FREE_TIER", "PAID_TIER"])
        self.assertEqual(
            [e.value for e in _ssot.DomainContext],
            ["TECHNICAL_OPS", "CONSUMER_LEGAL", "REGULATORY_COMPLIANCE", "GENERAL_ANALYSIS"],
        )
        self.assertEqual([e.value for e in _ssot.EntropyStatus], ["NOMINAL", "WARNING", "BLOCKED"])

        self.assertEqual(_ssot.normalize_slot_alias("GEMINI_API_KEY"), "GEMINI_PRIMARY")
        self.assertEqual(_ssot.normalize_slot_alias("gemini_api_key_2"), "GEMINI_BACKUP_2")
        self.assertEqual(_ssot.normalize_slot_alias("GEMINI_API_KEY3"), "GEMINI_BACKUP_3")
        self.assertEqual(_ssot.normalize_slot_alias("CUSTOM_TEST_SLOT"), "CUSTOM_TEST_SLOT")
        self.assertEqual(_ssot.normalize_vault_provider("sync"), _ssot.VaultProvider.SYNC)
        self.assertEqual(_ssot.normalize_vault_provider("OLLAMA_SELF_HOSTED"), _ssot.VaultProvider.OLLAMA_SELF_HOSTED)
        self.assertEqual(_ssot.mask_tail_only("AQ.Ab8R9NTestSecret1234"), "••••1234")
        self.assertEqual(_ssot.mask_tail_only("sk-or-v1-abcd9999"), "••••9999")
        self.assertIn("OPENROUTER_PRIMARY", _ssot.ROTATION_NOTICE_SLOTS)
        self.assertIn("OMNIS_SYNC_PRIMARY", _ssot.ROTATION_NOTICE_SLOTS)
        self.assertIn("GEMINI_PRIMARY", _ssot.ROTATION_NOTICE_SLOTS)

    def test_02_topology_euler_invariant_and_entropy_warning_band(self) -> None:
        # χ = β₀ - β₁ + β₂ => pro β₀=1, β₁=5, β₂=0 platí χ = -4
        betti = _topology.calculate_betti_numbers(6, 10, 0)
        self.assertEqual(betti["beta0"], 1)
        self.assertEqual(betti["beta1"], 5)
        self.assertEqual(betti["beta2"], 0)
        self.assertEqual(betti["euler_chi"], -4)
        self.assertEqual(_topology.calculate_euler_characteristic(6, 10, 0), -4)
        self.assertEqual(_ssot.compute_euler_characteristic(1, 5, 0), -4)

        topo = _ssot.TopologyMetrics(
            betti_0=1,
            betti_1=5,
            betti_2=0,
            euler_chi=-4,
            shannon_entropy=2.068,
            entropy_limit=2.08,
            stress_tensor_sigma=0.18,
            coherence_score=0.92,
        )
        self.assertEqual(topo.entropy_status, _ssot.EntropyStatus.WARNING)
        self.assertAlmostEqual(topo.entropy_margin, 0.012, places=4)
        self.assertTrue(topo.g5_invariant_ok)

        self.assertEqual(_ssot.compute_entropy_status(1.89), _ssot.EntropyStatus.NOMINAL)
        self.assertEqual(_ssot.compute_entropy_status(1.90), _ssot.EntropyStatus.WARNING)
        self.assertEqual(_ssot.compute_entropy_status(2.068), _ssot.EntropyStatus.WARNING)
        self.assertEqual(_ssot.compute_entropy_status(2.08), _ssot.EntropyStatus.BLOCKED)

        # Nekonzistence χ vs β₀ − β₁ + β₂ musí být odmítnuta
        with self.assertRaises(ValueError):
            _ssot.TopologyMetrics(
                betti_0=1,
                betti_1=5,
                betti_2=0,
                euler_chi=1,
                shannon_entropy=1.2,
                entropy_limit=2.08,
                stress_tensor_sigma=0.2,
                coherence_score=0.9,
            )

        high_sigma = _ssot.TopologyMetrics(
            betti_0=1,
            betti_1=0,
            betti_2=0,
            euler_chi=1,
            shannon_entropy=1.0,
            entropy_limit=2.08,
            stress_tensor_sigma=0.85,
            coherence_score=0.9,
        )
        self.assertFalse(high_sigma.g5_invariant_ok)

    @unittest.skipUnless(HAS_PYDANTIC and HAS_FASTAPI, "Vyžaduje pydantic/fastapi (CI / Docker runtime)")
    def test_03_csr_graph_invariants_and_warning_margin(self) -> None:
        from backend.csr_graph import CsrKnowledgeGraph

        scores = {d: 0.85 for d in ("SYS", "ECON", "PSYCH", "ECO", "LAW", "SEC", "PHYS", "SOC")}
        graph = CsrKnowledgeGraph.build_8d_tensor_graph(scores)
        inv = graph.calculate_topological_invariants(scores)
        self.assertIn("betti_0", inv)
        self.assertIn("betti_1", inv)
        self.assertIn("betti_2", inv)
        self.assertIn("euler_chi", inv)
        self.assertEqual(inv["euler_chi"], inv["betti_0"] - inv["betti_1"] + inv["betti_2"])
        self.assertIn("entropy_margin", inv)
        self.assertIn(inv["entropy_status"], ("NOMINAL", "WARNING", "BLOCKED"))

    @unittest.skipUnless(HAS_PYDANTIC and HAS_FASTAPI, "Vyžaduje pydantic/fastapi (CI / Docker runtime)")
    def test_04_gatekeeper_norms_and_aq_key_redaction(self) -> None:
        from backend.gateway.gatekeeper import GatekeeperG1G6

        res = GatekeeperG1G6.validate_and_sanitize(
            query="Zkontroluj klíč AQ.Ab8R9NTestKeySecretXYZ123456 pro jan@example.cz",
            strict_tensor_gates=False,
        )
        self.assertIn("[REDACTED_KEY]", res.sanitized_query)
        self.assertIn("[REDACTED_PII]", res.sanitized_query)
        self.assertNotIn("Ab8R9NTestKeySecret", res.sanitized_query)

    @unittest.skipUnless(HAS_PYDANTIC and HAS_FASTAPI, "Vyžaduje pydantic/fastapi (CI / Docker runtime)")
    def test_05_gemini_pool_supports_aq_keys_aliases_and_tail_masking(self) -> None:
        from backend.gemini_service import GeminiKeyPool, is_valid_gemini_key_format

        self.assertTrue(is_valid_gemini_key_format("AQ.Ab8R9N_ValidGeminiToken00001234"))
        self.assertTrue(is_valid_gemini_key_format("AIzaSyValidGeminiToken000000005678"))
        self.assertFalse(is_valid_gemini_key_format("too short"))

        pool = GeminiKeyPool()
        pool.reload_from_vault(
            [
                ("GEMINI_API_KEY", "AQ.Ab8R9N_FirstKeyTail1111"),
                ("GEMINI_API_KEY2", "AIzaSySecondKeyTail2222"),
                ("GEMINI_API_KEY3", "AQ.Ab8R9N_ThirdKeyTail3333"),
            ],
            key_mode="AUTO",
        )
        self.assertEqual([e.name for e in pool.entries], ["GEMINI_PRIMARY", "GEMINI_BACKUP_2", "GEMINI_BACKUP_3"])
        self.assertEqual(pool.entries[0].masked, "••••1111")
        self.assertIsNotNone(pool.find_entry_index("GEMINI_API_KEY"))
        self.assertEqual(pool.find_entry_index("GEMINI_API_KEY3"), 2)

    @unittest.skipUnless(HAS_PYDANTIC and HAS_FASTAPI, "Vyžaduje pydantic/fastapi (CI / Docker runtime)")
    def test_06_cascade_exhaustion_sets_breaker_open_and_records_tier_attempts(self) -> None:
        from backend.app.llm_cascade import CircuitState, LLMCascadeRouter

        router = LLMCascadeRouter()
        router.reload_from_vault(
            {
                "gemini_entries": [("GEMINI_PRIMARY", "AQ.Ab8R9N_TestKey1111")],
                "groq_key": "gsk_test_000000000001",
                "openrouter_key": "sk-or-v1-test00000002",
                "mode": "all",
                "reset_breakers": True,
            }
        )

        async def _fail_openai(*args, **kwargs):  # noqa: ARG001
            provider_key = kwargs.get("provider_key", "groq")
            router._record_http_failure_meta(provider_key, 429, "10", detail="Rate limit", model_id=kwargs.get("model"))
            return None

        async def _fail_gemini(*args, **kwargs):  # noqa: ARG001
            router._record_http_failure_meta("gemini", 404, None, detail="Model not found", model_id=kwargs.get("model_override"))
            return None

        router._call_openai_compatible = _fail_openai  # type: ignore[method-assign]
        router._call_gemini_rest = _fail_gemini  # type: ignore[method-assign]

        out = asyncio.run(router.generate_completion([{"role": "user", "content": "Test"}]))
        self.assertEqual(out["status"], "fallback")
        self.assertEqual(out["cascade_state"], CircuitState.OPEN.value)
        self.assertEqual(out["error_code"], "PROVIDERS_UNAVAILABLE")
        self.assertIn("CircuitBreaker OPEN", out["provider"])
        self.assertTrue(len(out["tier_attempts"]) >= 2)
        self.assertEqual(router.get_breaker_status()["cascade_state"], "OPEN")

    def test_07_ssot_models_serialization_and_vault_service_contracts(self) -> None:
        vault_src = (self.ROOT / "backend" / "vault_config_service.py").read_text(encoding="utf-8")
        router_src = (self.ROOT / "backend" / "remote_config_router.py").read_text(encoding="utf-8")
        gatekeeper_src = (self.ROOT / "backend" / "gateway" / "gatekeeper.py").read_text(encoding="utf-8")
        gemini_src = (self.ROOT / "backend" / "gemini_service.py").read_text(encoding="utf-8")
        init_sql = (self.ROOT / "backend" / "db" / "init.sql").read_text(encoding="utf-8")
        mig_0003 = (self.ROOT / "alembic" / "versions" / "0003_vault_telemetry_and_slot_aliases.py").read_text(encoding="utf-8")

        self.assertIn("ISO/IEC 42001 Sec. 8.2", gatekeeper_src)
        self.assertIn("nařízení (EU) 2024/1689", gatekeeper_src)
        self.assertIn("NIS2 čl. 21", gatekeeper_src)
        self.assertIn("NIST SP 800-207", gatekeeper_src)
        self.assertIn("GDPR čl. 5, 25, 32", gatekeeper_src)
        self.assertIn(r"AQ\.", gatekeeper_src)
        self.assertIn("AQ.", gemini_src)

        for symbol in (
            "verify_model_registry_live",
            "sync_vault_key_telemetry",
            "build_vault_snapshot",
            "build_billing_snapshot",
            "_validate_prompt_policy_payload",
            "Ollama endpoint není nakonfigurován",
        ):
            self.assertIn(symbol, vault_src)

        self.assertIn("/admin/config/models/verify", router_src)
        self.assertIn("vault_snapshot", router_src)
        self.assertIn("local_quota", router_src)
        self.assertIn("endpoint_url", init_sql)
        self.assertIn("last_http_status", init_sql)
        self.assertIn("is_available", init_sql)
        self.assertIn("0002_schema_variable_parity", mig_0003)

        snap = _ssot.VaultSnapshot(
            active_admin_model_id="gemini-3.5-flash",
            selection_mode=_ssot.VaultSelectionMode.AUTO_ROTATION,
            total_key_count=8,
            active_key_count=7,
            paused_key_count=1,
            rotation_notice_required=True,
            rotation_notice_slots=["GEMINI_PRIMARY", "OPENROUTER_PRIMARY"],
            billing=_ssot.BillingCostSnapshot(
                billing_tier=_ssot.BillingTier.FREE_TIER,
                estimated_token_value_usd=0.042,
                estimated_token_value_czk=0.99,
                actual_billed_usd=0.0,
                actual_billed_czk=0.0,
            ),
        )
        self.assertEqual(snap.paused_key_count, 1)

        with self.assertRaises(ValueError):
            _ssot.VaultSnapshot(
                active_admin_model_id="gemini-3.5-flash",
                selection_mode=_ssot.VaultSelectionMode.AUTO_ROTATION,
                total_key_count=8,
                active_key_count=7,
                paused_key_count=0,
            )

        local_q = _ssot.LocalQuotaStatus(requests_used=12, requests_limit=120, tokens_used=1024, tokens_limit=50000)
        tel = _ssot.CascadeFailureTelemetry(
            infra_ready=True,
            infra_status_label="Infra (/readyz): OK",
            cascade_state=_ssot.CircuitBreakerState.OPEN,
            local_quota=local_q,
            provider_error_summary="HTTP 429 on Tier 1",
            tier_attempts=[
                _ssot.TierAttemptTelemetry(
                    tier_index=1,
                    provider=_ssot.VaultProvider.GROQ,
                    model_id="llama-3.3-70b-versatile",
                    slot_alias="GROQ_PRIMARY",
                    http_status=429,
                    latency_ms=115,
                    error_code="HTTP_429",
                    error_detail="Rate limit",
                )
            ],
        )
        self.assertEqual(tel.cascade_state, _ssot.CircuitBreakerState.OPEN)


if __name__ == "__main__":
    unittest.main()
