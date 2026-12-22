"""Add orthogonal 8D dimension_weights and deep_dive_axes JSONB columns.

Revision ID: 0005_orthogonal_8d_weights_and_deep_dive
Revises: 0004_iam_users_sessions_quotas
Create Date: 2026-12-22 09:00:00.000000
"""

from __future__ import annotations

from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa
from sqlalchemy.dialects import postgresql

revision: str = "0005_orthogonal_8d_weights_and_deep_dive"
down_revision: Union[str, Sequence[str], None] = "0004_iam_users_sessions_quotas"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None

_DEFAULT_8D_WEIGHTS_JSON = (
    '{"SYS":0.125,"ECON":0.125,"PSYCH":0.125,"ECO":0.125,'
    '"LAW":0.125,"SEC":0.125,"PHYS":0.125,"SOC":0.125}'
)
_TARGET_TABLES = ("impact_matrix_metrics", "impact_matrices", "tensor_states_8d")


def _jsonb_type(dialect_name: str) -> sa.types.TypeEngine:
    if dialect_name == "postgresql":
        return postgresql.JSONB(astext_type=sa.Text())
    return sa.JSON()


def _weights_default(dialect_name: str) -> sa.elements.TextClause:
    if dialect_name == "postgresql":
        return sa.text(f"'{_DEFAULT_8D_WEIGHTS_JSON}'::jsonb")
    return sa.text(f"'{_DEFAULT_8D_WEIGHTS_JSON}'")


def _deep_dive_default(dialect_name: str) -> sa.elements.TextClause:
    if dialect_name == "postgresql":
        return sa.text("'[]'::jsonb")
    return sa.text("'[]'")


def upgrade() -> None:
    bind = op.get_bind()
    dialect_name = bind.dialect.name
    inspector = sa.inspect(bind)
    existing_tables = set(inspector.get_table_names())

    jsonb_col_type = _jsonb_type(dialect_name)
    weights_default = _weights_default(dialect_name)
    deep_dive_default = _deep_dive_default(dialect_name)

    for table_name in _TARGET_TABLES:
        if table_name not in existing_tables:
            continue
        existing_cols = {c["name"] for c in inspector.get_columns(table_name)}
        if "dimension_weights" not in existing_cols:
            op.add_column(
                table_name,
                sa.Column(
                    "dimension_weights",
                    jsonb_col_type,
                    nullable=False,
                    server_default=weights_default,
                ),
            )
        if "deep_dive_axes" not in existing_cols:
            op.add_column(
                table_name,
                sa.Column(
                    "deep_dive_axes",
                    jsonb_col_type,
                    nullable=False,
                    server_default=deep_dive_default,
                ),
            )


def downgrade() -> None:
    bind = op.get_bind()
    inspector = sa.inspect(bind)
    existing_tables = set(inspector.get_table_names())

    for table_name in reversed(_TARGET_TABLES):
        if table_name not in existing_tables:
            continue
        existing_cols = {c["name"] for c in inspector.get_columns(table_name)}
        if "deep_dive_axes" in existing_cols:
            op.drop_column(table_name, "deep_dive_axes")
        if "dimension_weights" in existing_cols:
            op.drop_column(table_name, "dimension_weights")
