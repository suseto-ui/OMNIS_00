"""Schema and variable parity migration across PG17 init.sql, SQLAlchemy ORM, and Mobile Sync.

Revision ID: 0002_schema_variable_parity
Revises: 0001_initial_schema
Create Date: 2026-12-11 08:00:00.000000
"""

from __future__ import annotations

from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa

revision: str = "0002_schema_variable_parity"
down_revision: Union[str, Sequence[str], None] = "0001_initial_schema"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


def _ensure_index(
    inspector: sa.Inspector,
    table_name: str,
    index_name: str,
    columns: list[str],
    unique: bool = False,
) -> None:
    existing = {idx["name"] for idx in inspector.get_indexes(table_name)}
    if index_name not in existing:
        op.create_index(index_name, table_name, columns, unique=unique)


def upgrade() -> None:
    bind = op.get_bind()
    dialect_name = bind.dialect.name
    inspector = sa.inspect(bind)
    existing_tables = set(inspector.get_table_names())

    # 1. messages superset parity (init.sql <-> SQLAlchemy ORM)
    if "messages" in existing_tables:
        msg_cols = {c["name"] for c in inspector.get_columns("messages")}
        msg_additions = [
            ("conversation_id", sa.Column("conversation_id", sa.String(), nullable=True)),
            ("user_id", sa.Column("user_id", sa.String(length=128), nullable=False, server_default="operator")),
            ("thread_id", sa.Column("thread_id", sa.String(length=128), nullable=False, server_default="thread_main")),
            ("thread_title", sa.Column("thread_title", sa.String(length=255), nullable=False, server_default="Hlavni vlakno")),
            ("cognitive_thoughts", sa.Column("cognitive_thoughts", sa.Text(), nullable=True)),
            ("cognitive_process", sa.Column("cognitive_process", sa.Text(), nullable=False, server_default="")),
            ("composite_score", sa.Column("composite_score", sa.Float(), nullable=False, server_default="0.5")),
            ("defense_tier", sa.Column("defense_tier", sa.String(length=32), nullable=False, server_default="APPROVED")),
            ("domain", sa.Column("domain", sa.String(length=64), nullable=False, server_default="SYSTEMS_INTELLIGENCE")),
            ("audit_commitment_hash", sa.Column("audit_commitment_hash", sa.String(length=128), nullable=True)),
            ("idempotency_key", sa.Column("idempotency_key", sa.String(length=128), nullable=True)),
            ("timestamp_ms", sa.Column("timestamp_ms", sa.BigInteger(), nullable=False, server_default="0")),
            ("updated_at", sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False)),
        ]
        for col_name, col_def in msg_additions:
            if col_name not in msg_cols:
                op.add_column("messages", col_def)

        inspector = sa.inspect(bind)
        _ensure_index(inspector, "messages", "ix_messages_conversation_id", ["conversation_id"], unique=False)
        _ensure_index(inspector, "messages", "ix_messages_user_id", ["user_id"], unique=False)
        _ensure_index(inspector, "messages", "ix_messages_thread_id", ["thread_id"], unique=False)

    # 2. omnis_messages mobile telemetry & quality columns
    if "omnis_messages" in existing_tables:
        om_cols = {c["name"] for c in inspector.get_columns("omnis_messages")}
        om_additions = [
            ("q_omnis_index", sa.Column("q_omnis_index", sa.Float(), nullable=True, server_default="0.5")),
            ("quality_tier", sa.Column("quality_tier", sa.String(length=32), nullable=True, server_default="VERIFIED")),
            ("confidence_score", sa.Column("confidence_score", sa.Float(), nullable=True, server_default="0.5")),
            ("reliability_status", sa.Column("reliability_status", sa.String(length=64), nullable=True, server_default="HIGH")),
            ("is_glitch_triggered", sa.Column("is_glitch_triggered", sa.Boolean(), nullable=True, server_default=sa.false())),
            ("topological_diagnostic", sa.Column("topological_diagnostic", sa.Text(), nullable=True)),
            ("audit_commitment_hash", sa.Column("audit_commitment_hash", sa.String(length=128), nullable=True)),
            ("proof_of_necessity", sa.Column("proof_of_necessity", sa.Text(), nullable=True)),
            ("suggested_clarifications", sa.Column("suggested_clarifications", sa.Text(), nullable=True)),
        ]
        for col_name, col_def in om_additions:
            if col_name not in om_cols:
                op.add_column("omnis_messages", col_def)

    # 3. PostgreSQL-only column & index parity (TIMESTAMPTZ, VARCHAR(64) hashes, GIN tsvector)
    if dialect_name == "postgresql":
        if "user_profiles" in existing_tables:
            # Převést pouze pokud je sloupec ještě bez časové zóny (zabrání dvojímu posunu existujícího TIMESTAMPTZ)
            op.execute(
                sa.text(
                    """
                    DO $$
                    BEGIN
                        IF EXISTS (
                            SELECT 1
                            FROM information_schema.columns
                            WHERE table_schema = 'public'
                              AND table_name = 'user_profiles'
                              AND column_name = 'birth_date'
                              AND data_type = 'timestamp without time zone'
                        ) THEN
                            ALTER TABLE public.user_profiles
                                ALTER COLUMN birth_date TYPE TIMESTAMPTZ USING birth_date AT TIME ZONE 'UTC';
                        END IF;
                    END
                    $$;
                    """
                )
            )
        if "zk_audit_ledger" in existing_tables:
            # Ensure SHA-256 hex hashes are clean VARCHAR(64) without CHAR blank padding
            op.execute(
                sa.text(
                    "ALTER TABLE public.zk_audit_ledger "
                    "ALTER COLUMN query_hash TYPE VARCHAR(64) USING TRIM(query_hash), "
                    "ALTER COLUMN commitment_hash TYPE VARCHAR(64) USING TRIM(commitment_hash);"
                )
            )
        if "vector_memories" in existing_tables:
            op.execute(
                sa.text(
                    "CREATE INDEX IF NOT EXISTS ix_vector_memories_content_gin "
                    "ON public.vector_memories USING gin (to_tsvector('simple', content));"
                )
            )


def downgrade() -> None:
    bind = op.get_bind()
    dialect_name = bind.dialect.name
    inspector = sa.inspect(bind)
    existing_tables = set(inspector.get_table_names())

    if dialect_name == "postgresql" and "vector_memories" in existing_tables:
        op.execute(sa.text("DROP INDEX IF EXISTS ix_vector_memories_content_gin;"))

    if "omnis_messages" in existing_tables:
        om_cols = {c["name"] for c in inspector.get_columns("omnis_messages")}
        for col_name in (
            "suggested_clarifications",
            "proof_of_necessity",
            "audit_commitment_hash",
            "topological_diagnostic",
            "is_glitch_triggered",
            "reliability_status",
            "confidence_score",
            "quality_tier",
            "q_omnis_index",
        ):
            if col_name in om_cols:
                op.drop_column("omnis_messages", col_name)

    if "messages" in existing_tables:
        msg_idxs = {idx["name"] for idx in inspector.get_indexes("messages")}
        for idx_name in ("ix_messages_thread_id", "ix_messages_user_id", "ix_messages_conversation_id"):
            if idx_name in msg_idxs:
                op.drop_index(idx_name, table_name="messages")
        msg_cols = {c["name"] for c in inspector.get_columns("messages")}
        for col_name in (
            "updated_at",
            "timestamp_ms",
            "idempotency_key",
            "audit_commitment_hash",
            "domain",
            "defense_tier",
            "composite_score",
            "cognitive_process",
            "cognitive_thoughts",
            "thread_title",
            "thread_id",
            "user_id",
            "conversation_id",
        ):
            if col_name in msg_cols:
                op.drop_column("messages", col_name)
