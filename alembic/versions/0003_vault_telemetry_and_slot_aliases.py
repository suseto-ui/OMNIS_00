"""Add vault telemetry columns, model availability verification fields, and reversible slot alias normalization.

Revision ID: 0003_vault_telemetry_and_slot_aliases
Revises: 0002_schema_variable_parity
Create Date: 2026-12-19 10:00:00.000000
"""

from __future__ import annotations

from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa

revision: str = "0003_vault_telemetry_and_slot_aliases"
down_revision: Union[str, Sequence[str], None] = "0002_schema_variable_parity"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


_SLOT_ALIAS_MIGRATION = (
    ("GEMINI_API_KEY", "GEMINI_PRIMARY"),
    ("GEMINI_API_KEY1", "GEMINI_PRIMARY"),
    ("GEMINI_API_KEY_1", "GEMINI_PRIMARY"),
    ("GEMINI_API_KEY2", "GEMINI_BACKUP_2"),
    ("GEMINI_API_KEY_2", "GEMINI_BACKUP_2"),
    ("GEMINI_API_KEY3", "GEMINI_BACKUP_3"),
    ("GEMINI_API_KEY_3", "GEMINI_BACKUP_3"),
)


def upgrade() -> None:
    bind = op.get_bind()
    inspector = sa.inspect(bind)
    existing_tables = set(inspector.get_table_names())

    if "secret_vault" in existing_tables:
        sv_cols = {c["name"] for c in inspector.get_columns("secret_vault")}
        if "endpoint_url" not in sv_cols:
            op.add_column("secret_vault", sa.Column("endpoint_url", sa.String(length=500), nullable=True))
        if "last_http_status" not in sv_cols:
            op.add_column("secret_vault", sa.Column("last_http_status", sa.Integer(), nullable=True))

        # Sjednocení starých názvů slotů na kanonické názvy bez přepsání existujících kanonických záznamů.
        for legacy_slot, canonical_slot in _SLOT_ALIAS_MIGRATION:
            has_canonical = bind.execute(
                sa.text("SELECT 1 FROM secret_vault WHERE slot_name = :slot"),
                {"slot": canonical_slot},
            ).scalar()
            if not has_canonical:
                bind.execute(
                    sa.text("UPDATE secret_vault SET slot_name = :canonical WHERE slot_name = :legacy"),
                    {"canonical": canonical_slot, "legacy": legacy_slot},
                )

    if "model_registry" in existing_tables:
        mr_cols = {c["name"] for c in inspector.get_columns("model_registry")}
        if "is_available" not in mr_cols:
            op.add_column(
                "model_registry",
                sa.Column("is_available", sa.Boolean(), nullable=False, server_default=sa.true()),
            )
        if "availability_reason" not in mr_cols:
            op.add_column(
                "model_registry",
                sa.Column("availability_reason", sa.String(length=255), nullable=True),
            )
        if "last_verified_at" not in mr_cols:
            op.add_column(
                "model_registry",
                sa.Column("last_verified_at", sa.DateTime(timezone=True), nullable=True),
            )


def downgrade() -> None:
    bind = op.get_bind()
    inspector = sa.inspect(bind)
    existing_tables = set(inspector.get_table_names())

    if "model_registry" in existing_tables:
        mr_cols = {c["name"] for c in inspector.get_columns("model_registry")}
        for col_name in ("last_verified_at", "availability_reason", "is_available"):
            if col_name in mr_cols:
                op.drop_column("model_registry", col_name)

    if "secret_vault" in existing_tables:
        sv_cols = {c["name"] for c in inspector.get_columns("secret_vault")}
        for col_name in ("last_http_status", "endpoint_url"):
            if col_name in sv_cols:
                op.drop_column("secret_vault", col_name)
