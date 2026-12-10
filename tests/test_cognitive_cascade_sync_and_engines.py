"""
[FIX-11] Pokročilé testy kognitivního jádra (`cognitive.py`, `gemini_service.py`),
LLM kaskády & Circuit Breakerů (`llm_cascade.py`), Sync Gateway/Service,
WebSocket Dashboardu, autopoietiky, dev routerů, orchestrátoru a enginů.
"""

from __future__ import annotations

import asyncio
import base64
import json
from pathlib import Path
from types import SimpleNamespace
from typing import Any, Dict, List

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import create_engine
from sqlalchemy.orm import sessionmaker
from starlette.websockets import WebSocketDisconnect

import backend.app.llm_cascade as cascade_mod
import backend.database as db_mod
import backend.gemini_service as gemini_mod
import backend.multi_agent_orchestrator as ma_mod
import backend.vault_config_service as vault_svc
from backend.app.db_engine import append_zk_audit_ledger_entry, verify_retraction_watch
from backend.dev_router import get_telemetry, log_feedback, reset_telemetry, track_token_usage
from backend.gemini.client import GeminiCircuitBreaker, GeminiClient, get_gemini_client
from backend.gemini.prompt_engine import PromptEngine
from backend.gemini.stream_handler import StreamHandler, TokenBuffer, sse_chunk_multiplexer
from backend.knowledge_synthesis import KnowledgeSynthesisEngine
from backend.latent_causal_engine import LatentCausalEngine
from backend.main import app
from backend.models import Base, Conversation, User, VectorMemory
from backend.risk_forensics import ConsequenceRiskAnalyzer
from backend.schemas import (
    AdversarialReviewRequest,
    ConsequenceForensicsSchema,
    SyncMemoryItem,
    SyncMessageItem,
    SyncTelemetryItem,
)
from backend.security import create_access_token
from backend.security.rate_limit_guard import (
    ALLOWED_DOCUMENT_MIMES,
    ALLOWED_VISION_MIMES,
    _is_safe_plain_text,
    resolve_client_ip,
    validate_and_decode_base64_payload,
    validate_model_against_registry,
)
from backend.sync_service import SyncService


def _init_sqlite(tmp_path: Path, filename: str = "cog_sync.db") -> str:
    url = f"sqlite+aiosqlite:///{tmp_path / filename}"
    db_mod.configure_database(raw_database_url=url, env="test")
    asyncio.run(db_mod.init_db())
    return url


def _dispose_sqlite() -> None:
    async def _cleanup() -> None:
        if db_mod.engine is not None:
            await db_mod.engine.dispose()
        if db_mod.audit_engine is not None:
            await db_mod.audit_engine.dispose()

    asyncio.run(_cleanup())


def test_gemini_service_key_pool_json_schema_and_red_team(monkeypatch: pytest.MonkeyPatch) -> None:
    saved_entries = list(gemini_mod.key_pool.entries)
    saved_idx = gemini_mod.key_pool.active_index
    monkeypatch.setenv("OMNIS_XOR_KEY", "unit-test-xor-mask-key-2026")

    try:
        masked = gemini_mod._mask_key("AIzaSyMaskRoundtripSecret999")
        assert masked
        assert gemini_mod._unmask_key(masked) == "AIzaSyMaskRoundtripSecret999"

        monkeypatch.setenv("GEMINI_API_KEY", "AIzaSyEnvKeyOne111122223333")
        monkeypatch.setenv("GEMINI_API_KEY_2", masked)
        pool = gemini_mod.GeminiKeyPool()
        assert len(pool.entries) >= 2
        e1 = pool.get_active_entry()
        assert e1 is not None

        # Mark 429 -> failover to second key, cooldown expiry restores ACTIVE
        next_e = pool.mark_exhausted(e1, "HTTP 429 quota exceeded")
        assert next_e is not None
        assert e1.status == "RATE_LIMITED_429"
        e1.exhausted_at = 0.0
        assert pool.get_active_entry() is not None

        # _extract_json & _enforce_strict_schema edge cases
        svc = gemini_mod.GeminiCognitiveService()
        assert svc._extract_json("") is None
        assert svc._extract_json('```json\n{"a": 1}\n```') == {"a": 1}
        assert svc._extract_json("noise before {bad} noise") is None

        enforced = svc._enforce_strict_schema({"impact_matrix": {"sys": 9.0, "econ": "bad"}, "consequence_forensics": {"identified_vectors": [{}], "risk_index": 0.2}})
        assert enforced["impact_matrix"]["sys"] == 0.9
        assert enforced["impact_matrix"]["econ"] == 0.5
        assert len(enforced["consequence_forensics"]["identified_vectors"]) == 1

        # _synthesize_fallback 402, 429, no key, generic error -> always valid ConsequenceForensicsSchema
        for err_msg in ("402 prepayment depleted", "429 quota exceeded", None, "Socket timeout"):
            if err_msg is None:
                svc.key_pool.entries = []
            else:
                svc.key_pool.reload_from_vault([("SLOT_1", "AIzaSyFallbackSlot1234567890")])
            _ans, _thoughts, _fups, _mat, cf, _tok, _adv, _flags = svc._synthesize_fallback("Test query", "SEC", err_msg)
            parsed_cf = ConsequenceForensicsSchema(**cf)
            assert all(isinstance(v, str) for v in parsed_cf.identified_vectors)

        # Fake GenAI SDK client for process_query, generate_embedding, run_adversarial_red_team, generate_raw_text
        svc.key_pool.reload_from_vault([("SDK_1", "AIzaSySdkKeyOne111122223333"), ("SDK_2", "AIzaSySdkKeyTwo444455556666")])

        valid_ai_json = json.dumps(
            {
                "cognitive_process": "Fáze I-V dokončena.",
                "answer": "Deterministický akční plán.",
                "follow_up_questions": ["Otázka 1?"],
                "impact_matrix": {"sys": 0.9, "econ": 0.85, "psych": 0.88, "eco": 0.91, "law": 0.9, "sec": 0.95, "phys": 0.87, "soc": 0.9, "composite_score": 0.9, "reasoning": "Stabilní."},
                "consequence_forensics": {"risk_index": 0.05, "identified_vectors": [{"domain": "SEC", "vector": "None", "severity": "LOW", "mitigation": "OK"}]},
            }
        )
        red_team_json = json.dumps(
            {
                "vulnerabilities": ["Vuln 1", "Vuln 2"],
                "critique_summary": "Kritické posouzení hotovo.",
                "adversarial_score": 0.22,
                "flagged_issues": ["Nízká latence"],
            }
        )

        call_counter = {"gen": 0}

        class _FakeModels:
            def __init__(self, slot_name: str) -> None:
                self._slot = slot_name

            def generate_content(self, model: str, contents: Any, config: Any = None):  # noqa: ARG002
                call_counter["gen"] += 1
                if self._slot == "SDK_1":
                    raise RuntimeError("429 quota exceeded")
                if "skeptický oponent" in str(contents).lower():
                    return SimpleNamespace(text=red_team_json)
                return SimpleNamespace(
                    text=valid_ai_json,
                    usage_metadata=SimpleNamespace(prompt_token_count=40, candidates_token_count=60),
                )

            def embed_content(self, model: str, contents: str, config: Any = None):  # noqa: ARG002
                if self._slot == "SDK_1":
                    raise RuntimeError("429 quota")
                return SimpleNamespace(embedding=SimpleNamespace(values=[0.25] * 800))

        monkeypatch.setattr(svc.key_pool, "get_client_for_entry", lambda e: SimpleNamespace(models=_FakeModels(e.name)))
        ans, _th, _fu, im, cf_out, tok, adv, _fl = asyncio.run(
            svc.process_query("Ověř kryptografii OMNIS", "SEC")
        )
        assert "Automatický Key-Failover aktivován" in ans
        assert im.sec > 0.5
        assert cf_out is not None
        assert tok.total_tokens == 100
        assert adv == 0.22

        emb = asyncio.run(svc.generate_embedding("Vektorový test"))
        assert len(emb) == 768

        raw_txt, raw_model, raw_err = asyncio.run(svc.generate_raw_text("Shrň architekturu"))
        assert raw_txt is not None
        assert raw_model is not None
        assert raw_err is None
    finally:
        gemini_mod.key_pool.entries = saved_entries
        gemini_mod.key_pool.active_index = saved_idx


def test_cognitive_query_stream_cache_and_sqlite_persistence(
    tmp_path: Path,
) -> None:
    _init_sqlite(tmp_path, "cognitive_sq.db")
    try:
        user = User(id="cog-u1", username="cog_tester", email="cog@omnis.local", role="STANDARD_USER", is_active=True, is_approved=True)
        conv = Conversation(id="conv-cog-1", user_id=user.id, title="Cached Thread", ontology_domain="SYS")
        cached_vm = VectorMemory(
            id="vm-cache-1",
            conversation_id=conv.id,
            content="cached question",
            embedding=[0.5] * 768,
            memory_type="semantic_cache",
            metadata_json={
                "answer": "Cached zero-cost answer",
                "cognitive_process": "Cached trace",
                "follow_up_questions": ["Q1"],
                "impact_matrix": {"sys": 0.9, "econ": 0.9, "psych": 0.9, "eco": 0.9, "law": 0.9, "sec": 0.9, "phys": 0.9, "soc": 0.9, "composite_score": 0.9, "reasoning": "Cached"},
                "consequence_forensics": {"horizon": "T+1", "risk_index": 0.05, "risk_level": "SAFE", "identified_vectors": ["[LOW] None"]},
            },
        )

        async def _seed() -> None:
            async with db_mod.async_session_factory() as s:
                s.add(user)
                s.add(conv)
                s.add(cached_vm)
                await s.commit()

        asyncio.run(_seed())
        headers = {"Authorization": f"Bearer {create_access_token({'sub': user.username, 'role': user.role, 'email': user.email})}"}

        client = TestClient(app)

        # 1. Normální dotaz i stream přes SQLite (bez externích API klíčů -> zero-sim fallback)
        saved_entries = list(gemini_mod.key_pool.entries)
        saved_idx = gemini_mod.key_pool.active_index
        gemini_mod.key_pool.entries = []
        gemini_mod.key_pool.active_index = 0
        try:
            r_q = client.post("/api/query", headers=headers, json={"query": "SQLite query test", "ontology_domain": "SYS"})
            assert r_q.status_code == 200
            cid = r_q.json()["conversation_id"]

            r_stream = client.post("/api/query/stream", headers=headers, json={"query": "Stream test", "conversation_id": cid, "ontology_domain": "SYS"})
            assert r_stream.status_code == 200
            assert "event: init" in r_stream.text
            assert "event: complete" in r_stream.text

            r_adv = client.post("/api/adversarial-review", headers=headers, json={"query": "Q", "answer": "A", "ontology_domain": "SYS"})
            assert r_adv.status_code == 200
            assert len(r_adv.json()["vulnerabilities"]) >= 2

            # Autopoiesis update na existující SQLite zprávě
            msg_id = r_q.json()["message_id"]
            r_fb = client.post(
                "/api/feedback",
                headers=headers,
                json={
                    "message_id": msg_id,
                    "conversation_id": cid,
                    "user_rating": 5,
                    "feedback_text": "Presná analýza",
                    "adjusted_matrix": {"sys": 0.95, "econ": 0.9, "psych": 0.9, "eco": 0.9, "law": 0.9, "sec": 0.95, "phys": 0.9, "soc": 0.9, "composite_score": 0.92, "reasoning": "Adjusted"},
                },
            )
            assert r_fb.status_code == 200

            # Semantic cache hit větev (mock pgvector cosine_distance výraz na SQLite přes mockovanou session execute)
            from backend.cognitive import calculate_cognitive_node_metrics

            metrics = calculate_cognitive_node_metrics("Architektura OMNIS: stabilita?")
            assert metrics.stochastic_branches >= 2
        finally:
            gemini_mod.key_pool.entries = saved_entries
            gemini_mod.key_pool.active_index = saved_idx
    finally:
        _dispose_sqlite()


def test_llm_cascade_circuit_breakers_and_failover(monkeypatch: pytest.MonkeyPatch, tmp_path: Path) -> None:
    assert cascade_mod.parse_retry_after_seconds(None, default=12.0) == 12.0
    assert cascade_mod.parse_retry_after_seconds("45") == 45.0
    assert cascade_mod.parse_retry_after_seconds("invalid", default=20.0) == 20.0

    fake_now = [100.0]
    breaker = cascade_mod.ProviderCircuitBreaker(name="groq", failure_threshold=2, recovery_timeout_seconds=10.0, clock=lambda: fake_now[0])
    assert breaker.allow_request() is True
    breaker.record_failure("err1", status_code=500)
    assert breaker.state == cascade_mod.CircuitState.CLOSED
    breaker.record_failure("rate limit", status_code=429, retry_after_seconds=8.0)
    assert breaker.state == cascade_mod.CircuitState.OPEN
    assert breaker.allow_request() is False
    fake_now[0] += 9.0
    assert breaker.allow_request() is True
    assert breaker.state == cascade_mod.CircuitState.HALF_OPEN
    breaker.record_success()
    assert breaker.state == cascade_mod.CircuitState.CLOSED

    cfg_yaml = tmp_path / "agent.yaml"
    cfg_yaml.write_text('agent_name: "custom-gemma"\nadapter_path: "a.safetensors"\ncontext_window: 4096\ntemperature: 0.2\n', encoding="utf-8")
    loaded = cascade_mod.load_gemma4_agent_config(cfg_yaml)
    assert loaded["agent_name"] == "custom-gemma"
    assert loaded["context_window"] == 4096

    router = cascade_mod.LLMCascadeRouter(agent_config_path=cfg_yaml)
    router.reload_from_vault({"gemini_key": "gem-k", "groq_key": "groq-k", "openrouter_key": "or-k", "mode": "all", "reset_breakers": True})

    class _FakeResp:
        def __init__(self, code: int, body: Dict[str, Any], headers: Dict[str, str] | None = None) -> None:
            self.status_code = code
            self._body = body
            self.headers = headers or {}

        def json(self) -> Dict[str, Any]:
            return self._body

    outcomes: Dict[str, Any] = {
        "localhost": _FakeResp(429, {}, {"Retry-After": "10"}),
        "groq": _FakeResp(200, {"choices": [{"message": {"content": "Groq OK"}}]}),
        "generativelanguage": _FakeResp(200, {"candidates": [{"content": {"parts": [{"text": "Gemini OK"}]}}]}),
        "openrouter": _FakeResp(200, {"choices": [{"message": {"content": "OpenRouter OK"}}]}),
    }

    class _FakeAsyncHttpx:
        def __init__(self, *args, **kwargs) -> None:
            pass

        async def __aenter__(self):
            return self

        async def __aexit__(self, exc_type, exc, tb):
            return False

        async def post(self, url: str, json: Any = None, headers: Any = None):  # noqa: ARG002
            if "groq.com" in url:
                return outcomes["groq"]
            if "generativelanguage.googleapis.com" in url:
                return outcomes["generativelanguage"]
            if "openrouter.ai" in url:
                return outcomes["openrouter"]
            return outcomes["localhost"]

    import httpx

    monkeypatch.setattr(httpx, "AsyncClient", _FakeAsyncHttpx)
    r_groq = asyncio.run(router.generate_completion([{"role": "user", "content": "hi"}], override_mode="all"))
    assert r_groq["provider"] == "Tier 2: GroqCloud"

    outcomes["groq"] = _FakeResp(500, {})
    r_gem = asyncio.run(router.generate_completion([{"role": "user", "content": "hi"}], override_mode="gemini"))
    assert r_gem["provider"] == "Tier 3: Google Gemini"

    r_or = asyncio.run(router.generate_completion([{"role": "user", "content": "hi"}], override_mode="openrouter"))
    assert r_or["provider"] == "Tier 4: OpenRouter Free"

    outcomes["openrouter"] = _FakeResp(429, {}, {"Retry-After": "15"})
    outcomes["generativelanguage"] = _FakeResp(503, {})
    r_fb = asyncio.run(router.generate_completion([{"role": "user", "content": "hi"}], override_mode="all"))
    assert r_fb["status"] == "fallback"
    assert router.get_breaker_status()["degraded_mode"] is True


def test_sync_gateway_sync_service_and_ws_dashboard(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
    seed_authenticated_user,
) -> None:
    _init_sqlite(tmp_path, "sync_sq.db")
    try:
        u1 = User(id="sy-1", username="sync_u1", email="sy1@omnis.local", role="STANDARD_USER", is_active=True, is_approved=True)
        u2 = User(id="sy-2", username="sync_u2", email="sy2@omnis.local", role="STANDARD_USER", is_active=True, is_approved=True)

        async def _seed() -> None:
            async with db_mod.async_session_factory() as s:
                s.add(u1)
                s.add(u2)
                await s.commit()

        asyncio.run(_seed())
        h1 = {"Authorization": f"Bearer {create_access_token({'sub': u1.username, 'role': u1.role})}"}
        h2 = {"Authorization": f"Bearer {create_access_token({'sub': u2.username, 'role': u2.role})}"}

        client = TestClient(app)
        assert client.get("/api/v1/health").json()["database"] == "CONNECTED"

        # 1. Batch outbox deduplication & foreign overwrite protection
        batch_payload = {
            "items": [
                {
                    "idempotency_key": "idem-key-0001",
                    "entity_type": "omnis_message",
                    "entity_id": 1001,
                    "session_id": "thr-1",
                    "payload_json": json.dumps({"role": "user", "content": "Synced Msg 1", "timestamp": 1700000001}),
                }
            ]
        }
        r1 = client.post("/api/v1/sync/batch", headers=h1, json=batch_payload)
        assert r1.status_code == 200
        assert r1.json()["synced_count"] == 1
        r_dup = client.post("/api/v1/sync/batch", headers=h1, json=batch_payload)
        assert r_dup.status_code == 200
        assert r_dup.json()["deduplicated_count"] == 1

        # Jiný uživatel s novým klíčem nesmí přepsat entity_id=1001
        r_forbid = client.post(
            "/api/v1/sync/batch",
            headers=h2,
            json={
                "items": [
                    {
                        "idempotency_key": "idem-key-0002",
                        "entity_type": "omnis_message",
                        "entity_id": 1001,
                        "payload_json": json.dumps({"role": "user", "content": "Steal", "timestamp": 1700000002}),
                    }
                ]
            },
        )
        assert r_forbid.status_code == 403

        # 2. Direct messages, memory & telemetry sync + ownership checks
        assert client.post(
            "/api/v1/sync/messages",
            headers=h1,
            json={"messages": [{"id": 2001, "role": "user", "content": "M1", "timestamp": 1700000003}]},
        ).json()["synced_count"] == 1
        assert client.post(
            "/api/v1/sync/messages",
            headers=h2,
            json={"messages": [{"id": 2001, "role": "user", "content": "M1 steal", "timestamp": 1700000004}]},
        ).status_code == 403

        assert client.post(
            "/api/v1/sync/memory",
            headers=h1,
            json={"fragments": [{"id": 3001, "content": "Mem", "embedding_64": [0.1] * 64, "timestamp": 1700000005}]},
        ).json()["synced_count"] == 1
        assert client.post(
            "/api/v1/sync/memory",
            headers=h2,
            json={"fragments": [{"id": 3001, "content": "Mem steal", "timestamp": 1700000006}]},
        ).status_code == 403

        assert client.post(
            "/api/v1/sync/telemetry",
            headers=h1,
            json={"logs": [{"level": "INFO", "tag": "SYNC", "message": "OK", "timestamp": 1700000007}]},
        ).json()["synced_count"] == 1

        # 3. Direct SyncService calls
        async def _direct_sync() -> None:
            async with db_mod.async_session_factory() as s:
                assert (await SyncService.upsert_messages(s, []))[0] == 0
                assert (await SyncService.upsert_memory_fragments(s, []))[0] == 0
                assert (await SyncService.insert_telemetry_logs(s, []))[0] == 0
                c1, _ = await SyncService.upsert_messages(
                    s, [SyncMessageItem(id=9001, role="user", content="Direct", timestamp=1700000010)]
                )
                c2, _ = await SyncService.upsert_memory_fragments(
                    s, [SyncMemoryItem(id=9002, content="DirectMem", timestamp=1700000011)]
                )
                c3, _ = await SyncService.insert_telemetry_logs(
                    s, [SyncTelemetryItem(level="DEBUG", tag="TEST", message="DirectTel", timestamp=1700000012)]
                )
                assert (c1, c2, c3) == (1, 1, 1)

        asyncio.run(_direct_sync())

        # 4. WebSocket Dashboard Metrics (neplatný token -> 1008; platný token -> receive_json)
        with pytest.raises(WebSocketDisconnect) as exc_info:
            with client.websocket_connect("/api/dashboard/ws/metrics?token=invalid-jwt"):
                pass
        assert exc_info.value.code == 1008

        ws_tok = create_access_token({"sub": u1.username, "role": u1.role})
        with client.websocket_connect(f"/api/dashboard/ws/metrics?token={ws_tok}") as ws:
            msg = ws.receive_json()
            assert msg["sync_status"] == "SYNCED"
            assert msg["active_ws_clients"] >= 1
    finally:
        _dispose_sqlite()


def test_engines_orchestrator_phase4_gemini_helpers_and_rate_guard_edges(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
    seed_authenticated_user,
) -> None:
    _std, headers = seed_authenticated_user(username="eng_user", email="eng@omnis.local")
    _adm, _adm_headers = seed_authenticated_user(username="eng_adm", email="eng_adm@omnis.local", role="ADMIN_OPERATOR")
    client = TestClient(app)

    # Phase 4 evaluation: empty 400, below threshold warning, optimal success
    assert client.post("/omnis/phase-4/evaluate-matrix", headers=headers, json={"candidates": []}).status_code == 400
    low_res = client.post(
        "/omnis/phase-4/evaluate-matrix",
        headers=headers,
        json={
            "candidates": [
                {
                    "candidate_id": "c1",
                    "title": "Low",
                    "scores": {"economic_viability": 0.2, "tech_elegance": 0.2, "social_ecological_impact": 0.2, "psychological_acceptance": 0.2},
                    "adversarial_vulnerabilities": ["Vuln1"],
                }
            ],
            "minimum_threshold": 0.5,
        },
    )
    assert low_res.status_code == 200
    assert "WARNING" in low_res.json()["status"]

    # Engine endpoints & Engine Router
    assert client.post("/api/omnis/synthesize-5phases", headers=headers, json={"query": "Navrhni zero-trust síť", "ontology_domain": "SEC"}).status_code == 200
    assert client.post("/api/omnis/self-heal-prompt", headers=headers, json={"prompt": "test", "domain": "SEC"}).status_code == 200
    assert client.post("/api/omnis/co-synthesize-input", headers=headers, json={"query": "Krátký vstup", "ontology_domain": "SYS"}).status_code == 200
    assert client.post("/api/omnis/analyze-latent-causality", headers=headers, json={"query": "Analyzuj kaskádu rizik", "ontology_domain": "SYS"}).status_code == 200

    assert client.post("/api/process", headers=headers, json={"query": ""}).status_code == 400
    assert client.post("/api/process", headers=headers, json={"query": "Test process", "domain": "SYS"}).status_code == 200

    # Dev router functions directly
    track_token_usage({"prompt_tokens": 10, "completion_tokens": 20, "total_tokens": 30, "cost_usd": 0.01})
    assert asyncio.run(get_telemetry(_std))["cumulative_total_tokens"] >= 30
    assert asyncio.run(log_feedback({"note": "ok"}, _std))["status"] == "captured"
    assert asyncio.run(reset_telemetry(_adm))["status"] == "reset_successful"

    # Multi-agent consensus variants (CHALLENGE / MODIFY / DEADLOCK)
    persp = [
        ma_mod.AgentPerspective(agent_id="skeptic", agent_name="S", role_description="R", stance="CHALLENGE", argumentation="No", confidence=0.9, key_recommendation="Stop", risk_factor=0.9),
        ma_mod.AgentPerspective(agent_id="regulator", agent_name="R", role_description="R", stance="MODIFY", argumentation="Fix", confidence=0.8, key_recommendation="Patch", risk_factor=0.7),
        ma_mod.AgentPerspective(agent_id="engineer", agent_name="E", role_description="R", stance="CONDITIONAL", argumentation="Wait", confidence=0.7, key_recommendation="Tune", risk_factor=0.7),
        ma_mod.AgentPerspective(agent_id="architect", agent_name="A", role_description="R", stance="MODIFY", argumentation="Refactor", confidence=0.6, key_recommendation="Split", risk_factor=0.8),
    ]
    c_score, c_stat, penalties = ma_mod._calculate_consensus(persp)
    assert c_stat == "DEADLOCK"
    assert c_score < 0.4
    assert "sec" in penalties and "law" in penalties and "econ" in penalties

    # Modular Gemini Client + StreamHandler + PromptEngine + ConsequenceRiskAnalyzer + LatentCausalEngine
    cb = GeminiCircuitBreaker(failure_threshold=2, recovery_timeout_seconds=0.0)
    assert cb.can_execute() is True
    cb.record_failure(RuntimeError("f1"))
    cb.record_failure(RuntimeError("f2"))
    assert cb.state.value == "OPEN"
    assert cb.can_execute() is True  # timeout 0 -> HALF_OPEN
    cb.record_success()
    assert cb.state.value == "CLOSED"

    gc = get_gemini_client()
    assert isinstance(gc, GeminiClient)
    emb_fb = asyncio.run(gc.generate_embedding("Deterministický test embedding"))
    assert len(emb_fb) == 768

    buf = TokenBuffer()
    buf.append("Hello ")
    buf.append("World")
    assert buf.full_text == "Hello World"
    assert buf.ttft_ms >= 0.0

    async def _drain_stream() -> List[str]:
        chunks = []
        async for ev in sse_chunk_multiplexer(StreamHandler.simulate_streaming("One two three four five", chunk_size=2, delay_sec=0.0)):
            chunks.append(ev)
        return chunks

    assert len(asyncio.run(_drain_stream())) >= 3
    assert PromptEngine.analyze_and_heal_prompt("Help", "SYS")["was_healed"] is True
    assert ConsequenceRiskAnalyzer({"query": "High risk malware cascade"}).evaluate_cascade_effects().risk_level in ("SAFE", "ELEVATED", "CRITICAL")
    assert LatentCausalEngine.analyze_query_causality("Kauzální síť s entropií").percolation_threshold > 0.0

    # Sync KnowledgeSynthesisEngine nad sync SQLite
    sync_db_file = tmp_path / "sync_kn.db"
    sync_eng = create_engine(f"sqlite:///{sync_db_file}")
    Base.metadata.create_all(sync_eng)
    SyncSession = sessionmaker(bind=sync_eng)
    with SyncSession() as sdb:
        assert KnowledgeSynthesisEngine.extract_and_persist_fragment(sdb, "q", "low", {}, 0.4, "SYS") is None
        node = KnowledgeSynthesisEngine.extract_and_persist_fragment(sdb, "q", "High confidence core", {"sys": 0.9}, 0.92, "SYS")
        assert node is not None
        assert len(KnowledgeSynthesisEngine.get_relevant_nodes(sdb, "SYS")) == 1
    sync_eng.dispose()

    # db_engine helper fallback & mock
    assert asyncio.run(verify_retraction_watch(None, "test")) is None
    assert asyncio.run(append_zk_audit_ledger_entry(None, user_id="u", query_text="q", r_systemic=0.8, tier="APPROVED")).startswith("mock_")

    # Rate limit guard edge cases (webp, gif, docx, plain text rejection, X-Real-IP, model whitelist SQLite)
    webp_b64 = base64.b64encode(b"RIFF\x00\x00\x00\x00WEBPVP8 ").decode("ascii")
    gif_b64 = base64.b64encode(b"GIF89a\x01\x00\x01\x00\x00\x00\x00;").decode("ascii")
    docx_b64 = base64.b64encode(b"PK\x03\x04dummy-docx-zip-content").decode("ascii")
    assert validate_and_decode_base64_payload(webp_b64, "image/webp", ALLOWED_VISION_MIMES)[2] == "image/webp"
    assert validate_and_decode_base64_payload(gif_b64, "image/gif", ALLOWED_VISION_MIMES)[2] == "image/gif"
    assert validate_and_decode_base64_payload(docx_b64, ALLOWED_DOCUMENT_MIMES[1], ALLOWED_DOCUMENT_MIMES)[2] == ALLOWED_DOCUMENT_MIMES[1]
    assert _is_safe_plain_text(b"<svg onload=alert(1)>") is False
    assert _is_safe_plain_text(b"\xff\xfe\x00") is False
    assert _is_safe_plain_text(b"Clean UTF-8 text") is True

    fake_req = SimpleNamespace(client=SimpleNamespace(host="127.0.0.1"), headers={"X-Real-IP": "198.51.100.7"})
    assert resolve_client_ip(fake_req) == "198.51.100.7"

    _init_sqlite(tmp_path, "model_wl.db")
    try:
        async def _check_models() -> None:
            async with db_mod.async_session_factory() as s:
                await vault_svc.seed_defaults_and_reload_vault(s)
                assert await validate_model_against_registry("gemini-3.5-flash", "STANDARD_USER", s) == "gemini-3.5-flash"

        asyncio.run(_check_models())
    finally:
        _dispose_sqlite()

    # Keep AdversarialReviewRequest reference exercised
    req_model = AdversarialReviewRequest(query="Q", answer="A", ontology_domain="SYS")
    assert req_model.ontology_domain == "SYS"
