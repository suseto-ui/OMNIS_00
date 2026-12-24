"""
O.M.N.I.S. APEX v4.5.0-GA — Sjednocená sada pytest testů pro ortogonální 8D rovinu.
Ověřuje:
1. 1:1 paritu rovnoměrného a váženého harmonického průměru (H_w při 1/8 = 0.125) a projekci na simplex (w_min = 0.04).
2. Zachování veto-efektu při fatálním selhání v jediné doméně (LAW = 0.08) i při minimální váze 0.04.
3. Bezchybný průchod bohatého 8D analytického textu přes GatekeeperG1G6 bez falešné GatekeeperChainException
   a odmítnutí bool/None/NaN/Inf dříve, než vstoupí do výpočtu nebo ořezu.
4. Průchod POST /api/process s domain_weights i bez nich při zachování ConfigDict(extra="forbid").
"""

from __future__ import annotations

import asyncio
import importlib.util
import math
from types import SimpleNamespace
from unittest.mock import AsyncMock, MagicMock

import pytest

from backend.gateway.gatekeeper import (
    GatekeeperChainException,
    GatekeeperG1G6,
    evaluate_impact_matrix_guarded,
)
from backend.omnis_pipeline import (
    CANONICAL_8D_DOMAINS,
    ORTHOGONAL_8D_DEFINITIONS,
    assemble_omnis_cognitive_cycle,
    compute_akge8d_harmonic_composite,
    phase_1_semantic_deconstruction,
    phase_2_transdisciplinary_crossing,
    phase_3_immediate_action_plan,
    phase_4_deterministic_execution,
    phase_5_impact_matrix_and_reflection,
    validate_domain_weights_strict,
)


def _legacy_uniform_harmonic(scores: dict[str, float], p_sigma: float = 0.0) -> float:
    inv_sum = sum(1.0 / max(0.01, min(1.0, scores[d])) for d in CANONICAL_8D_DOMAINS)
    return max(0.0, min(1.0, round((8.0 / inv_sum) - p_sigma, 4)))


def test_weighted_harmonic_matches_uniform_1_to_1():
    scores = {
        "SYS": 0.92,
        "ECON": 0.84,
        "PSYCH": 0.78,
        "ECO": 0.88,
        "LAW": 0.95,
        "SEC": 0.90,
        "PHYS": 0.81,
        "SOC": 0.86,
    }
    uniform_weights = {d: 0.125 for d in CANONICAL_8D_DOMAINS}
    expected = _legacy_uniform_harmonic(scores, p_sigma=0.04)

    res_default = compute_akge8d_harmonic_composite(scores, p_sigma=0.04)
    res_explicit = compute_akge8d_harmonic_composite(
        scores, p_sigma=0.04, domain_weights=uniform_weights
    )
    assert res_default == expected
    assert res_explicit == expected


def test_veto_effect_at_law_0_08_even_with_minimum_weight():
    healthy_scores = {d: 0.95 for d in CANONICAL_8D_DOMAINS}
    fatal_law_scores = {**healthy_scores, "LAW": 0.08}
    skewed_weights = {
        "SYS": 1.0,
        "ECON": 0.0,
        "PSYCH": 0.0,
        "ECO": 0.0,
        "LAW": 0.0,
        "SEC": 0.0,
        "PHYS": 0.0,
        "SOC": 0.0,
    }

    p1 = phase_1_semantic_deconstruction("Audit kontraktační API brány", "LEGAL_COMPLIANCE")
    p2 = phase_2_transdisciplinary_crossing(
        p1, domain_weights=skewed_weights, domain_scores=fatal_law_scores
    )
    p3 = phase_3_immediate_action_plan(p1, p2)
    p4 = phase_4_deterministic_execution(p1, p2, p3)
    p5 = phase_5_impact_matrix_and_reflection(
        p1,
        p2,
        p3,
        p4,
        raw_scores=fatal_law_scores,
        parsed_vulnerabilities=["Porušení GDPR čl. 5"],
        domain_weights=skewed_weights,
    )

    # Simplex projekce drží sum(w_d) == 1.0 a každá osa >= 0.04 (extrémní sklon: SYS=0.72, ostatní=0.04)
    assert math.isclose(sum(p5.dimension_weights.values()), 1.0, abs_tol=1e-6)
    assert all(w >= 0.04 for w in p5.dimension_weights.values())
    assert math.isclose(p5.dimension_weights["LAW"], 0.04, abs_tol=1e-6)
    assert math.isclose(p5.dimension_weights["SYS"], 0.72, abs_tol=1e-6)

    # LAW=0.08 i při váze 0.04 srazí kompozitní skóre hluboko pod průměr zdravých os (~0.66 místo 0.95)
    assert p5.composite_score < 0.70
    assert "LAW" in p5.deep_dive_axes
    assert "SYS" in p5.deep_dive_axes
    assert "LAW" in p2.deep_dive_axes
    assert "ECON" in p2.marginal_axes
    law_text = p2.domain_mappings["LAW (Pravidla, invarianty a limity)"]
    assert "[Diagnóza / Riziko]:" in law_text
    assert "-> [Mechanismus]:" in law_text
    assert "-> [Opatření / Invariant]:" in law_text
    assert "Kontrolní řádek [okrajová osa]:" in p2.domain_mappings["ECON (Ekonomika zdrojů a energie)"]


def test_balanced_healthy_profile_has_no_artificial_deep_dive_axes():
    p1 = phase_1_semantic_deconstruction("Rychlá kontrola parity systému", "SYSTEMS_INTELLIGENCE")
    p2 = phase_2_transdisciplinary_crossing(p1)
    p3 = phase_3_immediate_action_plan(p1, p2)
    p4 = phase_4_deterministic_execution(p1, p2, p3)
    healthy = {d: 0.90 for d in CANONICAL_8D_DOMAINS}

    p5 = phase_5_impact_matrix_and_reflection(
        p1,
        p2,
        p3,
        p4,
        raw_scores=healthy,
        parsed_vulnerabilities=["Minor latency jitter"],
        domain_weights={d: 0.125 for d in CANONICAL_8D_DOMAINS},
    )
    assert p5.deep_dive_axes == []


def test_rejects_bool_none_nan_inf_before_computation():
    for bad_val in (True, False, None, float("nan"), float("inf"), float("-inf"), -0.1):
        with pytest.raises(ValueError):
            validate_domain_weights_strict({"SYS": bad_val, "ECON": 0.5})

        with pytest.raises(GatekeeperChainException) as exc_info:
            GatekeeperG1G6.validate_and_sanitize(
                query="Validní kontrola vah domén v 8D matici",
                domain_weights={"SYS": bad_val, "ECON": 0.5},
                strict_tensor_gates=True,
            )
        assert exc_info.value.gate_id == "G5"


def test_rich_8d_analytical_text_passes_gatekeeper_without_false_exception():
    rich_text = (
        "Architektonický rozbor PostgreSQL 17, FastAPI a Jetpack Compose offline-first synchronizace: "
        "SYS Diagnóza: SPOF v uzlu replikace -> Mechanismus: blokující zámky -> Opatření: idempotentní outbox. "
        "ECON Diagnóza: vysoká spotřeba tokenů -> Mechanismus: redundantní kontext -> Opatření: vážená hloubka. "
        "LAW Diagnóza: požadavek EU AI Act čl. 13 -> Mechanismus: chybějící auditní stopa -> Invariant: SHA-256 chain. "
        "PHYS Diagnóza: HTTP 429/503 na mobilní síti -> Mechanismus: chybějící backoff -> Opatření: exponenciální retry."
    )
    weights = {"SYS": 0.40, "LAW": 0.30, "PHYS": 0.20, "ECON": 0.10}
    scores = {
        "SYS": 0.89,
        "ECON": 0.86,
        "PSYCH": 0.84,
        "ECO": 0.88,
        "LAW": 0.91,
        "SEC": 0.92,
        "PHYS": 0.82,
        "SOC": 0.85,
    }

    guarded = evaluate_impact_matrix_guarded(
        query=rich_text,
        domain_scores=scores,
        domain_weights=weights,
        system_stress_sigma=0.12,
    )
    assert guarded["sanitized_domain_scores"]["LAW"] == 0.91
    assert math.isclose(sum(guarded["sanitized_domain_weights"].values()), 1.0, abs_tol=1e-6)
    assert all(w >= 0.04 for w in guarded["sanitized_domain_weights"].values())
    assert len(guarded["gate_audit_trail"]) == 6
    assert all(step["passed"] for step in guarded["gate_audit_trail"])
    assert 0.80 <= guarded["win_win_win_score"] <= 0.95
    assert set(guarded["deep_dive_axes"]) >= {"SYS", "LAW", "PHYS"}


@pytest.mark.parametrize("with_weights", [False, True])
def test_api_process_endpoint_with_and_without_domain_weights(monkeypatch, with_weights: bool):
    fastapi = pytest.importorskip("fastapi")
    from fastapi.testclient import TestClient

    from backend import database as db_mod
    from backend.auth_router import get_current_user
    from backend.database import get_db
    import backend.engine_router as engine_router_mod

    app = fastapi.FastAPI()
    app.include_router(engine_router_mod.router)

    fake_user = SimpleNamespace(id="user-8d-test", role="ADMIN_OPERATOR", username="architect")
    fake_db = MagicMock()
    fake_db.commit = AsyncMock()
    fake_db.rollback = AsyncMock()

    async def _override_db():
        yield fake_db

    app.dependency_overrides[get_current_user] = lambda: fake_user
    app.dependency_overrides[get_db] = _override_db

    monkeypatch.setattr(engine_router_mod, "is_mock_session", lambda _db: True)
    monkeypatch.setattr(engine_router_mod, "set_pg_rls_context", AsyncMock())
    monkeypatch.setattr(engine_router_mod, "track_token_usage", lambda _usage: None)
    monkeypatch.setattr(
        engine_router_mod.rate_limiter,
        "check_and_reserve",
        AsyncMock(return_value=SimpleNamespace(limit=100, remaining=99)),
    )
    monkeypatch.setattr(
        engine_router_mod.rate_limiter,
        "record_usage_and_audit",
        AsyncMock(),
    )
    monkeypatch.setattr(db_mod, "is_mock_session", lambda _db: True)

    client = TestClient(app)
    body = {
        "query": "Navrhni odolnou topologii synchronizace Room v19 a PostgreSQL 17 s ohledem na GDPR a latenci.",
        "domain": "SYSTEMS_INTELLIGENCE",
    }
    if with_weights:
        body["domain_weights"] = {"SYS": 0.45, "LAW": 0.30, "PHYS": 0.25}

    resp = client.post("/api/process", json=body)
    assert resp.status_code == 200, resp.text
    data = resp.json()

    for expected_key in (
        "answer",
        "cognitive_process",
        "impact_matrix",
        "deep_dive_axes",
        "dimension_weights",
        "orthogonal_definitions",
        "consequence_forensics",
        "follow_up_questions",
        "token_usage",
        "created_at",
    ):
        assert expected_key in data

    assert data["orthogonal_definitions"] == ORTHOGONAL_8D_DEFINITIONS
    assert math.isclose(sum(data["dimension_weights"].values()), 1.0, abs_tol=1e-6)
    assert all(w >= 0.04 for w in data["dimension_weights"].values())

    if with_weights:
        assert "SYS" in data["deep_dive_axes"]
        assert "LAW" in data["deep_dive_axes"]
        assert "PHYS" in data["deep_dive_axes"]
    else:
        assert math.isclose(data["dimension_weights"]["SYS"], 0.125, abs_tol=1e-6)

    # Ověření ConfigDict(extra="forbid")
    bad_extra = client.post(
        "/api/process",
        json={**body, "unexpected_extra_field": "forbid_me"},
    )
    assert bad_extra.status_code == 422

    # Ověření odmítnutí bool/NaN/negativních vah ještě v Pydantic validátoru
    bad_weight = client.post(
        "/api/process",
        json={
            "query": "Test validace neplatných vah",
            "domain_weights": {"SYS": True},
        },
    )
    assert bad_weight.status_code == 422


def test_assemble_omnis_cognitive_cycle_reads_impact_matrix_weights():
    parsed = {
        "impact_matrix": {
            "sys": 0.90,
            "econ": 0.85,
            "psych": 0.88,
            "eco": 0.87,
            "law": 0.08,
            "sec": 0.91,
            "phys": 0.84,
            "soc": 0.89,
            "dimension_weights": {"SYS": 0.50, "SEC": 0.30, "LAW": 0.04},
            "adversarial_vulnerabilities": ["Kritická kolize s GDPR čl. 32"],
        }
    }
    output = asyncio.run(
        assemble_omnis_cognitive_cycle(
            raw_query="Audit uložení dat v cloudovém trezoru",
            ontology_domain="SECURITY_GOVERNANCE",
            gemini_parsed_response=parsed,
        )
    )
    assert "LAW" in output.phase5.deep_dive_axes
    assert "SYS" in output.phase5.deep_dive_axes
    assert output.composite_score < 0.75
