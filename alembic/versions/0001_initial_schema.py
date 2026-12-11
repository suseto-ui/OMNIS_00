"""Initial O.M.N.I.S. schema and idempotent column parity migration.

Revision ID: 0001_initial_schema
Revises:
Create Date: 2026-12-09 00:00:00.000000
"""

from __future__ import annotations

from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa

revision: str = "0001_initial_schema"
down_revision: Union[str, Sequence[str], None] = None
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


def _embedding_64_type(dialect_name: str) -> sa.types.TypeEngine:
    if dialect_name == "postgresql":
        from pgvector.sqlalchemy import Vector

        return Vector(64)
    return sa.JSON()


def _pg_uuid_type(dialect_name: str) -> sa.types.TypeEngine:
    if dialect_name == "postgresql":
        from sqlalchemy.dialects.postgresql import UUID as PG_UUID

        return PG_UUID(as_uuid=False)
    return sa.String(length=36)


def _ensure_index(inspector: sa.Inspector, table_name: str, index_name: str, columns: list[str], unique: bool = False) -> None:
    existing = {idx["name"] for idx in inspector.get_indexes(table_name)}
    if index_name not in existing:
        op.create_index(index_name, table_name, columns, unique=unique)


def upgrade() -> None:
    bind = op.get_bind()
    dialect_name = bind.dialect.name
    inspector = sa.inspect(bind)
    existing_tables = set(inspector.get_table_names())
    vec_64_type = _embedding_64_type(dialect_name)
    pg_uuid_type = _pg_uuid_type(dialect_name)

    if dialect_name == "postgresql":
        ext_rows = bind.execute(
            sa.text("SELECT extname FROM pg_extension WHERE extname IN ('vector', 'age', 'pgcrypto')")
        ).fetchall()
        installed_exts = {row[0] for row in ext_rows}
        for ext_name in ("vector", "age", "pgcrypto"):
            if ext_name not in installed_exts:
                op.execute(sa.text(f"CREATE EXTENSION IF NOT EXISTS {ext_name}"))

    if "users" not in existing_tables:
        op.create_table(
            "users",
            sa.Column("id", sa.String(), primary_key=True),
            sa.Column("username", sa.String(length=100), nullable=False),
            sa.Column("email", sa.String(length=255), nullable=False),
            sa.Column("hashed_password", sa.String(length=255), nullable=True),
            sa.Column("role", sa.String(length=50), nullable=True, server_default="STANDARD_USER"),
            sa.Column("is_active", sa.Boolean(), nullable=True, server_default=sa.true()),
            sa.Column("is_approved", sa.Boolean(), nullable=True, server_default=sa.false()),
            sa.Column("google_id", sa.String(length=255), nullable=True),
            sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        )
        op.create_index("ix_users_username", "users", ["username"], unique=True)
        op.create_index("ix_users_email", "users", ["email"], unique=True)
        op.create_index("ix_users_google_id", "users", ["google_id"], unique=True)
    else:
        user_cols = {c["name"] for c in inspector.get_columns("users")}
        if "is_approved" not in user_cols:
            op.add_column(
                "users",
                sa.Column("is_approved", sa.Boolean(), nullable=True, server_default=sa.false()),
            )

    if "user_profiles" not in existing_tables:
        op.create_table(
            "user_profiles",
            sa.Column("id", sa.String(), primary_key=True),
            sa.Column("user_id", sa.String(), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False, unique=True),
            sa.Column("avatar_url", sa.String(length=500), nullable=True),
            sa.Column("birth_date", sa.DateTime(timezone=True), nullable=True),
            sa.Column("preferences_json", sa.JSON(), nullable=True),
            sa.Column("bio", sa.Text(), nullable=True),
            sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        )

    if "conversations" not in existing_tables:
        op.create_table(
            "conversations",
            sa.Column("id", sa.String(), primary_key=True),
            sa.Column("user_id", sa.String(), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=True),
            sa.Column("title", sa.String(length=255), nullable=False),
            sa.Column("ontology_domain", sa.String(length=100), nullable=True, server_default="SYSTEMS_INTELLIGENCE"),
            sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
            sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
        )
        op.create_index("ix_conversations_ontology_domain", "conversations", ["ontology_domain"], unique=False)

    if "messages" not in existing_tables:
        op.create_table(
            "messages",
            sa.Column("id", pg_uuid_type, primary_key=True),
            sa.Column("conversation_id", sa.String(), sa.ForeignKey("conversations.id", ondelete="CASCADE"), nullable=True),
            sa.Column("user_id", sa.String(length=128), nullable=False, server_default="operator"),
            sa.Column("thread_id", sa.String(length=128), nullable=False, server_default="thread_main"),
            sa.Column("thread_title", sa.String(length=255), nullable=False, server_default="Hlavni vlakno"),
            sa.Column("role", sa.String(length=32), nullable=False),
            sa.Column("content", sa.Text(), nullable=False),
            sa.Column("cognitive_thoughts", sa.Text(), nullable=True),
            sa.Column("cognitive_process", sa.Text(), nullable=False, server_default=""),
            sa.Column("follow_up_questions", sa.JSON(), nullable=True),
            sa.Column("composite_score", sa.Float(), nullable=False, server_default="0.5"),
            sa.Column("defense_tier", sa.String(length=32), nullable=False, server_default="APPROVED"),
            sa.Column("domain", sa.String(length=64), nullable=False, server_default="SYSTEMS_INTELLIGENCE"),
            sa.Column("audit_commitment_hash", sa.String(length=128), nullable=True),
            sa.Column("idempotency_key", sa.String(length=128), nullable=True, unique=True),
            sa.Column("timestamp_ms", sa.BigInteger(), nullable=False, server_default="0"),
            sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
            sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
        )
        op.create_index("ix_messages_conversation_id", "messages", ["conversation_id"], unique=False)
        op.create_index("ix_messages_user_id", "messages", ["user_id"], unique=False)
        op.create_index("ix_messages_thread_id", "messages", ["thread_id"], unique=False)

    if "impact_matrix_metrics" not in existing_tables:
        op.create_table(
            "impact_matrix_metrics",
            sa.Column("id", sa.String(), primary_key=True),
            sa.Column("message_id", pg_uuid_type, sa.ForeignKey("messages.id", ondelete="CASCADE"), nullable=False),
            sa.Column("conversation_id", sa.String(), sa.ForeignKey("conversations.id", ondelete="CASCADE"), nullable=False),
            sa.Column("sys", sa.Float(), nullable=True),
            sa.Column("econ", sa.Float(), nullable=True),
            sa.Column("psych", sa.Float(), nullable=True),
            sa.Column("eco", sa.Float(), nullable=True),
            sa.Column("law", sa.Float(), nullable=True),
            sa.Column("sec", sa.Float(), nullable=True),
            sa.Column("phys", sa.Float(), nullable=True),
            sa.Column("soc", sa.Float(), nullable=True),
            sa.Column("composite_score", sa.Float(), nullable=True),
            sa.Column("reasoning", sa.Text(), nullable=True),
        )

    if "vector_memories" not in existing_tables:
        op.create_table(
            "vector_memories",
            sa.Column("id", sa.String(), primary_key=True),
            sa.Column("conversation_id", sa.String(), sa.ForeignKey("conversations.id", ondelete="CASCADE"), nullable=True),
            sa.Column("content", sa.Text(), nullable=False),
            sa.Column("embedding", sa.JSON(), nullable=True),
            sa.Column("embedding_64", vec_64_type, nullable=True),
            sa.Column("memory_type", sa.String(length=50), nullable=True),
            sa.Column("metadata_json", sa.JSON(), nullable=True),
            sa.Column("importance_score", sa.Float(), nullable=True),
            sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
        )
    else:
        vm_cols = {c["name"] for c in inspector.get_columns("vector_memories")}
        if "embedding_64" not in vm_cols:
            op.add_column("vector_memories", sa.Column("embedding_64", vec_64_type, nullable=True))

    if "omnis_syntheses" not in existing_tables:
        op.create_table(
            "omnis_syntheses",
            sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
            sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
            sa.Column("query", sa.Text(), nullable=False),
            sa.Column("ontology_domain", sa.String(length=100), nullable=True),
            sa.Column("formatted_answer", sa.Text(), nullable=False),
            sa.Column("cognitive_process", sa.Text(), nullable=True),
            sa.Column("composite_score", sa.Float(), nullable=True),
            sa.Column("phase_data", sa.JSON(), nullable=True),
        )
        op.create_index("ix_omnis_syntheses_id", "omnis_syntheses", ["id"], unique=False)
        op.create_index("ix_omnis_syntheses_ontology_domain", "omnis_syntheses", ["ontology_domain"], unique=False)

    if "impact_matrices" not in existing_tables:
        op.create_table(
            "impact_matrices",
            sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
            sa.Column("synthesis_id", sa.Integer(), sa.ForeignKey("omnis_syntheses.id", ondelete="CASCADE"), nullable=True),
            sa.Column("sys", sa.Float(), nullable=True),
            sa.Column("econ", sa.Float(), nullable=True),
            sa.Column("psych", sa.Float(), nullable=True),
            sa.Column("eco", sa.Float(), nullable=True),
            sa.Column("law", sa.Float(), nullable=True),
            sa.Column("sec", sa.Float(), nullable=True),
            sa.Column("phys", sa.Float(), nullable=True),
            sa.Column("soc", sa.Float(), nullable=True),
            sa.Column("reasoning", sa.Text(), nullable=True),
            sa.Column("adversarial_vulnerabilities", sa.JSON(), nullable=True),
        )

    if "risk_forensics" not in existing_tables:
        op.create_table(
            "risk_forensics",
            sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
            sa.Column("synthesis_id", sa.Integer(), sa.ForeignKey("omnis_syntheses.id", ondelete="CASCADE"), nullable=True),
            sa.Column("risk_index", sa.Float(), nullable=True),
            sa.Column("risk_level", sa.String(length=20), nullable=True),
            sa.Column("horizon", sa.String(length=50), nullable=True),
            sa.Column("vectors", sa.JSON(), nullable=True),
        )

    if "omnis_messages" not in existing_tables:
        op.create_table(
            "omnis_messages",
            sa.Column("id", sa.BigInteger().with_variant(sa.Integer(), "sqlite"), primary_key=True, autoincrement=False),
            sa.Column("idempotency_key", sa.String(length=128), nullable=True),
            sa.Column("role", sa.String(length=50), nullable=False),
            sa.Column("content", sa.Text(), nullable=False),
            sa.Column("cognitive_process", sa.Text(), nullable=True),
            sa.Column("follow_up_questions", sa.Text(), nullable=True),
            sa.Column("val_sys", sa.Float(), nullable=True),
            sa.Column("val_econ", sa.Float(), nullable=True),
            sa.Column("val_psych", sa.Float(), nullable=True),
            sa.Column("val_eco", sa.Float(), nullable=True),
            sa.Column("val_law", sa.Float(), nullable=True),
            sa.Column("val_sec", sa.Float(), nullable=True),
            sa.Column("val_phys", sa.Float(), nullable=True),
            sa.Column("val_soc", sa.Float(), nullable=True),
            sa.Column("composite_score", sa.Float(), nullable=True),
            sa.Column("domain", sa.String(length=100), nullable=True),
            sa.Column("attached_image_path", sa.String(length=255), nullable=True),
            sa.Column("timestamp", sa.BigInteger(), nullable=False),
            sa.Column("defense_tier", sa.String(length=50), nullable=True),
            sa.Column("defense_notes", sa.Text(), nullable=True),
            sa.Column("q_omnis_index", sa.Float(), nullable=True),
            sa.Column("quality_tier", sa.String(length=32), nullable=True),
            sa.Column("confidence_score", sa.Float(), nullable=True),
            sa.Column("reliability_status", sa.String(length=64), nullable=True),
            sa.Column("is_glitch_triggered", sa.Boolean(), nullable=True),
            sa.Column("topological_diagnostic", sa.Text(), nullable=True),
            sa.Column("audit_commitment_hash", sa.String(length=128), nullable=True),
            sa.Column("proof_of_necessity", sa.Text(), nullable=True),
            sa.Column("suggested_clarifications", sa.Text(), nullable=True),
            sa.Column("is_synced_to_postgres", sa.Boolean(), nullable=True),
            sa.Column("thread_id", sa.String(length=100), nullable=True),
            sa.Column("thread_title", sa.String(length=255), nullable=True),
            sa.Column("user_name", sa.String(length=100), nullable=True),
            sa.Column("synced_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        )
        op.create_index("ix_omnis_messages_idempotency_key", "omnis_messages", ["idempotency_key"], unique=True)
        op.create_index("ix_omnis_messages_thread_id", "omnis_messages", ["thread_id"], unique=False)
        op.create_index("ix_omnis_messages_user_name", "omnis_messages", ["user_name"], unique=False)
    else:
        om_cols = {c["name"] for c in inspector.get_columns("omnis_messages")}
        if "idempotency_key" not in om_cols:
            op.add_column("omnis_messages", sa.Column("idempotency_key", sa.String(length=128), nullable=True))
            _ensure_index(inspector, "omnis_messages", "ix_omnis_messages_idempotency_key", ["idempotency_key"], unique=True)

    if "omnis_memory_records" not in existing_tables:
        op.create_table(
            "omnis_memory_records",
            sa.Column("id", sa.BigInteger().with_variant(sa.Integer(), "sqlite"), primary_key=True, autoincrement=False),
            sa.Column("idempotency_key", sa.String(length=128), nullable=True),
            sa.Column("content", sa.Text(), nullable=False),
            sa.Column("embedding_64", vec_64_type, nullable=True),
            sa.Column("domain", sa.String(length=100), nullable=True),
            sa.Column("val_sys", sa.Float(), nullable=True),
            sa.Column("val_econ", sa.Float(), nullable=True),
            sa.Column("val_psych", sa.Float(), nullable=True),
            sa.Column("val_eco", sa.Float(), nullable=True),
            sa.Column("val_law", sa.Float(), nullable=True),
            sa.Column("val_sec", sa.Float(), nullable=True),
            sa.Column("val_phys", sa.Float(), nullable=True),
            sa.Column("val_soc", sa.Float(), nullable=True),
            sa.Column("importance_score", sa.Float(), nullable=True),
            sa.Column("timestamp", sa.BigInteger(), nullable=False),
            sa.Column("user_name", sa.String(length=100), nullable=True),
            sa.Column("synced_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        )
        op.create_index("ix_omnis_memory_records_idempotency_key", "omnis_memory_records", ["idempotency_key"], unique=True)
        op.create_index("ix_omnis_memory_records_user_name", "omnis_memory_records", ["user_name"], unique=False)
    else:
        omr_cols = {c["name"] for c in inspector.get_columns("omnis_memory_records")}
        if "embedding_64" not in omr_cols:
            op.add_column("omnis_memory_records", sa.Column("embedding_64", vec_64_type, nullable=True))
        if "idempotency_key" not in omr_cols:
            op.add_column("omnis_memory_records", sa.Column("idempotency_key", sa.String(length=128), nullable=True))
            _ensure_index(inspector, "omnis_memory_records", "ix_omnis_memory_records_idempotency_key", ["idempotency_key"], unique=True)

    if "omnis_telemetry" not in existing_tables:
        op.create_table(
            "omnis_telemetry",
            sa.Column("id", sa.BigInteger().with_variant(sa.Integer(), "sqlite"), primary_key=True, autoincrement=True),
            sa.Column("level", sa.String(length=20), nullable=False),
            sa.Column("tag", sa.String(length=50), nullable=False),
            sa.Column("message", sa.Text(), nullable=False),
            sa.Column("metadata_json", sa.Text(), nullable=True),
            sa.Column("timestamp", sa.BigInteger(), nullable=False),
            sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        )

    if "omnis_sync_outbox_receipts" not in existing_tables:
        op.create_table(
            "omnis_sync_outbox_receipts",
            sa.Column("idempotency_key", sa.String(length=128), primary_key=True),
            sa.Column("entity_type", sa.String(length=64), nullable=False),
            sa.Column("entity_id", sa.BigInteger().with_variant(sa.Integer(), "sqlite"), nullable=False),
            sa.Column("session_id", sa.String(length=128), nullable=True),
            sa.Column("caller_uid", sa.String(length=128), nullable=False),
            sa.Column("received_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        )
        op.create_index("ix_omnis_sync_outbox_receipts_session_id", "omnis_sync_outbox_receipts", ["session_id"], unique=False)

    if "audit_logs" not in existing_tables:
        op.create_table(
            "audit_logs",
            sa.Column("id", sa.String(), primary_key=True),
            sa.Column("actor_email", sa.String(length=255), nullable=False),
            sa.Column("target_email", sa.String(length=255), nullable=False),
            sa.Column("action", sa.String(length=50), nullable=False),
            sa.Column("details", sa.JSON(), nullable=True),
            sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        )

    if "knowledge_nodes" not in existing_tables:
        op.create_table(
            "knowledge_nodes",
            sa.Column("id", sa.String(), primary_key=True),
            sa.Column("domain", sa.String(length=100), nullable=True),
            sa.Column("semantic_core", sa.Text(), nullable=False),
            sa.Column("tensor_snapshot", sa.JSON(), nullable=True),
            sa.Column("confidence_score", sa.Float(), nullable=True),
            sa.Column("usage_count", sa.Integer(), nullable=True),
            sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        )
        op.create_index("ix_knowledge_nodes_domain", "knowledge_nodes", ["domain"], unique=False)

    if "rag_memory_64d" not in existing_tables:
        op.create_table(
            "rag_memory_64d",
            sa.Column("id", pg_uuid_type, primary_key=True),
            sa.Column("user_id", sa.String(length=128), nullable=False),
            sa.Column("thread_id", sa.String(length=128), nullable=False),
            sa.Column("domain", sa.String(length=64), nullable=False),
            sa.Column("content", sa.Text(), nullable=False),
            sa.Column("embedding", vec_64_type, nullable=False),
            sa.Column("importance_score", sa.Float(), nullable=False),
            sa.Column("metadata_json", sa.JSON(), nullable=False),
            sa.Column("idempotency_key", sa.String(length=128), nullable=True),
            sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
            sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
        )
        op.create_index("ix_rag_memory_64d_user_id", "rag_memory_64d", ["user_id"], unique=False)
        op.create_index("ix_rag_memory_64d_thread_id", "rag_memory_64d", ["thread_id"], unique=False)
        op.create_index("ix_rag_memory_64d_idempotency_key", "rag_memory_64d", ["idempotency_key"], unique=True)

    if "tensor_states_8d" not in existing_tables:
        op.create_table(
            "tensor_states_8d",
            sa.Column("id", pg_uuid_type, primary_key=True),
            sa.Column("user_id", sa.String(length=128), nullable=False),
            sa.Column("session_id", sa.String(length=128), nullable=False),
            sa.Column("val_sys", sa.Float(), nullable=False),
            sa.Column("val_econ", sa.Float(), nullable=False),
            sa.Column("val_psych", sa.Float(), nullable=False),
            sa.Column("val_eco", sa.Float(), nullable=False),
            sa.Column("val_law", sa.Float(), nullable=False),
            sa.Column("val_sec", sa.Float(), nullable=False),
            sa.Column("val_phys", sa.Float(), nullable=False),
            sa.Column("val_soc", sa.Float(), nullable=False),
            sa.Column("correlation_tensor_28", sa.JSON(), nullable=False),
            sa.Column("system_stress_sigma", sa.Float(), nullable=False),
            sa.Column("shannon_entropy", sa.Float(), nullable=False),
            sa.Column("percolation_active", sa.Boolean(), nullable=False),
            sa.Column("priority_profile", sa.String(length=64), nullable=False),
            sa.Column("state_hash", sa.String(length=128), nullable=False),
            sa.Column("idempotency_key", sa.String(length=128), nullable=True),
            sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
            sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
        )
        op.create_index("ix_tensor_states_8d_user_id", "tensor_states_8d", ["user_id"], unique=False)
        op.create_index("ix_tensor_states_8d_session_id", "tensor_states_8d", ["session_id"], unique=False)
        op.create_index("ix_tensor_states_8d_idempotency_key", "tensor_states_8d", ["idempotency_key"], unique=True)

    if "goals" not in existing_tables:
        op.create_table(
            "goals",
            sa.Column("id", pg_uuid_type, primary_key=True),
            sa.Column("user_id", sa.String(length=128), nullable=False),
            sa.Column("title", sa.String(length=500), nullable=False),
            sa.Column("description", sa.Text(), nullable=False),
            sa.Column("status", sa.String(length=64), nullable=False),
            sa.Column("priority", sa.Integer(), nullable=False),
            sa.Column("progress", sa.Float(), nullable=False),
            sa.Column("tasks_json", sa.JSON(), nullable=False),
            sa.Column("idempotency_key", sa.String(length=128), nullable=True),
            sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
            sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
        )
        op.create_index("ix_goals_user_id", "goals", ["user_id"], unique=False)
        op.create_index("ix_goals_status", "goals", ["status"], unique=False)
        op.create_index("ix_goals_idempotency_key", "goals", ["idempotency_key"], unique=True)

    if "rag_fragments" not in existing_tables:
        op.create_table(
            "rag_fragments",
            sa.Column("id", pg_uuid_type, primary_key=True),
            sa.Column("user_id", sa.String(length=128), nullable=False),
            sa.Column("thread_id", sa.String(length=128), nullable=False),
            sa.Column("domain", sa.String(length=64), nullable=False),
            sa.Column("title", sa.String(length=255), nullable=False),
            sa.Column("summary", sa.Text(), nullable=False),
            sa.Column("importance_score", sa.Float(), nullable=False),
            sa.Column("embedding_json", sa.JSON(), nullable=False),
            sa.Column("idempotency_key", sa.String(length=128), nullable=True),
            sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
            sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
        )
        op.create_index("ix_rag_fragments_user_id", "rag_fragments", ["user_id"], unique=False)
        op.create_index("ix_rag_fragments_thread_id", "rag_fragments", ["thread_id"], unique=False)
        op.create_index("ix_rag_fragments_idempotency_key", "rag_fragments", ["idempotency_key"], unique=True)

    if "zk_audit_ledger" not in existing_tables:
        op.create_table(
            "zk_audit_ledger",
            sa.Column("seq_id", sa.BigInteger().with_variant(sa.Integer(), "sqlite"), primary_key=True, autoincrement=True),
            sa.Column("entry_id", pg_uuid_type, nullable=False, unique=True),
            sa.Column("user_id", sa.String(length=128), nullable=False),
            sa.Column("query_hash", sa.String(length=64), nullable=False),
            sa.Column("r_systemic", sa.Float(), nullable=False),
            sa.Column("tier", sa.String(length=32), nullable=False),
            sa.Column("nonce", sa.String(length=64), nullable=False),
            sa.Column("override_active", sa.Boolean(), nullable=False),
            sa.Column("prev_hash", sa.String(length=64), nullable=False),
            sa.Column("commitment_hash", sa.String(length=64), nullable=False, unique=True),
            sa.Column("payload_json", sa.JSON(), nullable=False),
            sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
        )
        op.create_index("ix_zk_audit_ledger_user_id", "zk_audit_ledger", ["user_id"], unique=False)

    if "secret_vault" not in existing_tables:
        op.create_table(
            "secret_vault",
            sa.Column("id", sa.String(length=36), primary_key=True),
            sa.Column("slot_name", sa.String(length=100), nullable=False),
            sa.Column("provider", sa.String(length=50), nullable=False),
            sa.Column("encrypted_value", sa.Text(), nullable=False),
            sa.Column("masked_preview", sa.String(length=64), nullable=False),
            sa.Column("is_active", sa.Boolean(), nullable=False),
            sa.Column("priority", sa.Integer(), nullable=False),
            sa.Column("status", sa.String(length=40), nullable=False),
            sa.Column("fail_count", sa.Integer(), nullable=False),
            sa.Column("success_count", sa.Integer(), nullable=False),
            sa.Column("last_error", sa.Text(), nullable=True),
            sa.Column("rotated_by", sa.String(length=255), nullable=True),
            sa.Column("last_tested_at", sa.DateTime(timezone=True), nullable=True),
            sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
            sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
        )
        op.create_index("ix_secret_vault_slot_name", "secret_vault", ["slot_name"], unique=True)
        op.create_index("ix_secret_vault_provider", "secret_vault", ["provider"], unique=False)

    if "runtime_config" not in existing_tables:
        op.create_table(
            "runtime_config",
            sa.Column("key", sa.String(length=128), primary_key=True),
            sa.Column("value_json", sa.JSON(), nullable=False),
            sa.Column("description", sa.Text(), nullable=False),
            sa.Column("is_public_preauth", sa.Boolean(), nullable=False),
            sa.Column("updated_by", sa.String(length=255), nullable=True),
            sa.Column("version", sa.Integer(), nullable=False),
            sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
        )

    if "model_registry" not in existing_tables:
        op.create_table(
            "model_registry",
            sa.Column("model_id", sa.String(length=128), primary_key=True),
            sa.Column("provider", sa.String(length=50), nullable=False),
            sa.Column("display_name", sa.String(length=128), nullable=False),
            sa.Column("tier", sa.String(length=32), nullable=False),
            sa.Column("capabilities_json", sa.JSON(), nullable=False),
            sa.Column("allowed_roles_json", sa.JSON(), nullable=False),
            sa.Column("priority", sa.Integer(), nullable=False),
            sa.Column("max_tokens", sa.Integer(), nullable=False),
            sa.Column("is_enabled", sa.Boolean(), nullable=False),
            sa.Column("is_default_eco", sa.Boolean(), nullable=False),
            sa.Column("is_default_pro", sa.Boolean(), nullable=False),
            sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
        )
        op.create_index("ix_model_registry_provider", "model_registry", ["provider"], unique=False)

    if "prompt_policies" not in existing_tables:
        op.create_table(
            "prompt_policies",
            sa.Column("policy_key", sa.String(length=128), primary_key=True),
            sa.Column("category", sa.String(length=50), nullable=False),
            sa.Column("title", sa.String(length=255), nullable=False),
            sa.Column("content_text", sa.Text(), nullable=False),
            sa.Column("config_json", sa.JSON(), nullable=False),
            sa.Column("version", sa.Integer(), nullable=False),
            sa.Column("is_active", sa.Boolean(), nullable=False),
            sa.Column("min_role", sa.String(length=50), nullable=False),
            sa.Column("updated_by", sa.String(length=255), nullable=True),
            sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
        )
        op.create_index("ix_prompt_policies_category", "prompt_policies", ["category"], unique=False)


def downgrade() -> None:
    bind = op.get_bind()
    inspector = sa.inspect(bind)
    existing_tables = set(inspector.get_table_names())

    tables_drop_order = [
        "prompt_policies",
        "model_registry",
        "runtime_config",
        "secret_vault",
        "zk_audit_ledger",
        "rag_fragments",
        "goals",
        "tensor_states_8d",
        "rag_memory_64d",
        "knowledge_nodes",
        "audit_logs",
        "omnis_sync_outbox_receipts",
        "omnis_telemetry",
        "omnis_memory_records",
        "omnis_messages",
        "risk_forensics",
        "impact_matrices",
        "omnis_syntheses",
        "vector_memories",
        "impact_matrix_metrics",
        "messages",
        "conversations",
        "user_profiles",
        "users",
    ]
    for tbl in tables_drop_order:
        if tbl in existing_tables:
            op.drop_table(tbl)
