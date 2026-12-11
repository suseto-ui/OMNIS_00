"""
Runtime parity test suite validating Alembic 0001->0002 migrations on SQLite,
64D vector projection, unified SyncMessageItem telemetry round-trip, and /api/memory/sync UUID coercion.
"""

from __future__ import annotations

import math
from pathlib import Path

import pytest


def test_project_embedding_to_64d_normalized():
    from backend.database import project_embedding_to_64d

    vec_768 = [float((i % 13) + 1) * 0.1 for i in range(768)]
    vec_64 = project_embedding_to_64d(vec_768)
    assert len(vec_64) == 64
    norm = math.sqrt(sum(v * v for v in vec_64))
    assert abs(norm - 1.0) < 1e-4

    zero_vec = project_embedding_to_64d([0.0] * 768)
    assert len(zero_vec) == 64
    assert abs(math.sqrt(sum(v * v for v in zero_vec)) - 1.0) < 1e-4


def test_sync_message_item_carries_all_9_telemetry_fields():
    from backend.schemas.base import SyncMessageItem
    import backend.sync_gateway as sync_gw

    assert sync_gw.SyncMessageItem is SyncMessageItem
    item = SyncMessageItem(
        id=42,
        idempotency_key="outbox_omnis_message_abc",
        role="assistant",
        content="Test parity content",
        q_omnis_index=0.91,
        quality_tier="APEX",
        confidence_score=0.97,
        reliability_status="HIGH",
        is_glitch_triggered=True,
        topological_diagnostic="Drift < 0.02",
        audit_commitment_hash="a" * 64,
        proof_of_necessity="Proof OK",
        suggested_clarifications="Q1|Q2",
    )
    assert item.q_omnis_index == pytest.approx(0.91)
    assert item.quality_tier == "APEX"
    assert item.is_glitch_triggered is True
    assert item.audit_commitment_hash == "a" * 64


def test_memory_sync_uuid_coercion_deterministic():
    from backend.memory import _ensure_uuid_str

    u1 = _ensure_uuid_str("mem-msg-1")
    u2 = _ensure_uuid_str("mem-msg-1")
    assert u1 == u2
    assert len(u1) == 36
    assert _ensure_uuid_str("12345678-1234-5678-1234-567812345678") == "12345678-1234-5678-1234-567812345678"


def test_alembic_0001_to_0002_sqlite_upgrade_and_downgrade(tmp_path: Path):
    alembic_cfg_mod = pytest.importorskip("alembic.config")
    alembic_cmd = pytest.importorskip("alembic.command")
    sqlalchemy = pytest.importorskip("sqlalchemy")

    db_file = tmp_path / "parity_test.db"
    cfg = alembic_cfg_mod.Config(str(Path(__file__).resolve().parents[1] / "alembic.ini"))
    cfg.set_main_option("sqlalchemy.url", f"sqlite:///{db_file}")

    alembic_cmd.upgrade(cfg, "head")
    eng = sqlalchemy.create_engine(f"sqlite:///{db_file}")
    insp = sqlalchemy.inspect(eng)
    msg_cols = {c["name"] for c in insp.get_columns("messages")}
    omnis_cols = {c["name"] for c in insp.get_columns("omnis_messages")}
    assert {"conversation_id", "user_id", "cognitive_thoughts", "cognitive_process", "timestamp_ms"}.issubset(msg_cols)
    assert {"q_omnis_index", "quality_tier", "audit_commitment_hash", "suggested_clarifications"}.issubset(omnis_cols)

    alembic_cmd.downgrade(cfg, "0001_initial_schema")
    alembic_cmd.upgrade(cfg, "head")
    eng.dispose()
