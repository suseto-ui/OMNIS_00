"""Add IAM lifecycle columns, sessions, persistent quotas, four-eyes approvals, notes, and consent records.

Revision ID: 0004_iam_users_sessions_quotas
Revises: 0003_vault_telemetry_and_slot_aliases
Create Date: 2026-12-21 19:40:00.000000
"""

from __future__ import annotations

from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa
from sqlalchemy.dialects import postgresql

revision: str = "0004_iam_users_sessions_quotas"
down_revision: Union[str, Sequence[str], None] = "0003_vault_telemetry_and_slot_aliases"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None

_ACCOUNT_STATUS_VALUES = (
    "'PENDING_VERIFICATION'",
    "'ACTIVE'",
    "'SUSPENDED'",
    "'LOCKED_SECURITY'",
    "'OFFBOARDING'",
    "'DELETED_TOMBSTONE'",
)
_APPROVAL_STATUS_VALUES = (
    "'PENDING'",
    "'APPROVED'",
    "'REJECTED'",
    "'EXPIRED'",
    "'CANCELLED'",
)


def _jsonb_type(dialect_name: str) -> sa.types.TypeEngine:
    if dialect_name == "postgresql":
        return postgresql.JSONB(astext_type=sa.Text())
    return sa.JSON()


def _json_array_default(dialect_name: str) -> sa.elements.TextClause:
    if dialect_name == "postgresql":
        return sa.text("'[]'::jsonb")
    return sa.text("'[]'")


def _json_object_default(dialect_name: str) -> sa.elements.TextClause:
    if dialect_name == "postgresql":
        return sa.text("'{}'::jsonb")
    return sa.text("'{}'")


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


def _ensure_check_constraint(
    inspector: sa.Inspector,
    dialect_name: str,
    table_name: str,
    constraint_name: str,
    sql_expr: str,
) -> None:
    if dialect_name != "postgresql":
        return
    existing = {cc["name"] for cc in inspector.get_check_constraints(table_name)}
    if constraint_name not in existing:
        op.create_check_constraint(constraint_name, table_name, sql_expr)


def upgrade() -> None:
    bind = op.get_bind()
    dialect_name = bind.dialect.name
    inspector = sa.inspect(bind)
    existing_tables = set(inspector.get_table_names())
    jsonb_col_type = _jsonb_type(dialect_name)

    # 1. Extend public.users with backward-compatible IAM lifecycle columns
    if "users" in existing_tables:
        user_cols = {c["name"] for c in inspector.get_columns("users")}
        user_additions = [
            (
                "account_status",
                sa.Column(
                    "account_status",
                    sa.String(length=32),
                    nullable=False,
                    server_default="ACTIVE",
                ),
            ),
            (
                "token_version",
                sa.Column(
                    "token_version",
                    sa.Integer(),
                    nullable=False,
                    server_default="1",
                ),
            ),
            (
                "failed_login_count",
                sa.Column(
                    "failed_login_count",
                    sa.Integer(),
                    nullable=False,
                    server_default="0",
                ),
            ),
            (
                "locked_until",
                sa.Column("locked_until", sa.DateTime(timezone=True), nullable=True),
            ),
            (
                "last_login_at",
                sa.Column("last_login_at", sa.DateTime(timezone=True), nullable=True),
            ),
            (
                "status_reason",
                sa.Column("status_reason", sa.String(length=500), nullable=True),
            ),
            (
                "capability_scopes",
                sa.Column(
                    "capability_scopes",
                    jsonb_col_type,
                    nullable=False,
                    server_default=_json_array_default(dialect_name),
                ),
            ),
            (
                "anonymized_at",
                sa.Column("anonymized_at", sa.DateTime(timezone=True), nullable=True),
            ),
            (
                "updated_at",
                sa.Column(
                    "updated_at",
                    sa.DateTime(timezone=True),
                    nullable=False,
                    server_default=sa.func.now(),
                ),
            ),
        ]

        added_account_status = "account_status" not in user_cols
        for col_name, col_def in user_additions:
            if col_name not in user_cols:
                op.add_column("users", col_def)

        inspector = sa.inspect(bind)
        _ensure_check_constraint(
            inspector,
            dialect_name,
            "users",
            "ck_users_account_status",
            f"account_status IN ({', '.join(_ACCOUNT_STATUS_VALUES)})",
        )
        _ensure_check_constraint(
            inspector,
            dialect_name,
            "users",
            "ck_users_token_version_positive",
            "token_version >= 1",
        )
        _ensure_check_constraint(
            inspector,
            dialect_name,
            "users",
            "ck_users_failed_login_nonneg",
            "failed_login_count >= 0",
        )
        _ensure_index(inspector, "users", "ix_users_account_status", ["account_status"], unique=False)
        _ensure_index(inspector, "users", "ix_users_role_status", ["role", "account_status"], unique=False)

        # One-time synchronization of existing rows when account_status is first introduced
        if added_account_status:
            if dialect_name == "postgresql":
                bind.execute(
                    sa.text(
                        "UPDATE users SET account_status = 'SUSPENDED' WHERE is_active IS FALSE"
                    )
                )
                bind.execute(
                    sa.text(
                        "UPDATE users SET account_status = 'PENDING_VERIFICATION' "
                        "WHERE is_active IS TRUE AND is_approved IS FALSE"
                    )
                )
            else:
                bind.execute(
                    sa.text(
                        "UPDATE users SET account_status = 'SUSPENDED' WHERE is_active = 0"
                    )
                )
                bind.execute(
                    sa.text(
                        "UPDATE users SET account_status = 'PENDING_VERIFICATION' "
                        "WHERE is_active = 1 AND is_approved = 0"
                    )
                )

    # 2. public.user_sessions (active & revoked JWT/refresh sessions; stores SHA-256 hashes only)
    if "user_sessions" not in existing_tables:
        op.create_table(
            "user_sessions",
            sa.Column("id", sa.String(length=64), primary_key=True),
            sa.Column(
                "user_id",
                sa.String(length=64),
                sa.ForeignKey("users.id", ondelete="CASCADE"),
                nullable=False,
            ),
            sa.Column("jti_hash", sa.CHAR(length=64), nullable=False, unique=True),
            sa.Column("refresh_token_hash", sa.CHAR(length=64), nullable=True, unique=True),
            sa.Column("device_label", sa.String(length=120), nullable=True),
            sa.Column("platform", sa.String(length=32), nullable=False, server_default="android"),
            sa.Column("app_version_code", sa.Integer(), nullable=True),
            sa.Column("ip_masked", sa.String(length=64), nullable=True),
            sa.Column("user_agent_short", sa.String(length=160), nullable=True),
            sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()),
            sa.Column("last_seen_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()),
            sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
            sa.Column("revoked_at", sa.DateTime(timezone=True), nullable=True),
            sa.Column("revoked_by", sa.String(length=64), nullable=True),
            sa.Column("revoked_reason", sa.String(length=255), nullable=True),
        )
    inspector = sa.inspect(bind)
    if "user_sessions" in set(inspector.get_table_names()):
        _ensure_index(
            inspector,
            "user_sessions",
            "ix_user_sessions_user_revoked",
            ["user_id", "revoked_at"],
            unique=False,
        )
        existing_sess_idx = {idx["name"] for idx in inspector.get_indexes("user_sessions")}
        if "ix_user_sessions_active_user_expires" not in existing_sess_idx:
            if dialect_name == "postgresql":
                op.create_index(
                    "ix_user_sessions_active_user_expires",
                    "user_sessions",
                    ["user_id", "expires_at"],
                    unique=False,
                    postgresql_where=sa.text("revoked_at IS NULL"),
                )
            else:
                op.create_index(
                    "ix_user_sessions_active_user_expires",
                    "user_sessions",
                    ["user_id", "expires_at"],
                    unique=False,
                    sqlite_where=sa.text("revoked_at IS NULL"),
                )

    # 3. public.user_quota_policies (per-user override limits)
    if "user_quota_policies" not in existing_tables:
        op.create_table(
            "user_quota_policies",
            sa.Column(
                "user_id",
                sa.String(length=64),
                sa.ForeignKey("users.id", ondelete="CASCADE"),
                primary_key=True,
            ),
            sa.Column("rpm_limit", sa.Integer(), nullable=True),
            sa.Column("daily_token_budget", sa.BigInteger().with_variant(sa.Integer(), "sqlite"), nullable=True),
            sa.Column("max_payload_bytes", sa.Integer(), nullable=True),
            sa.Column("allowed_models_json", jsonb_col_type, nullable=True),
            sa.Column("boost_expires_at", sa.DateTime(timezone=True), nullable=True),
            sa.Column("reason", sa.String(length=500), nullable=False),
            sa.Column("updated_by", sa.String(length=64), nullable=False),
            sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()),
            sa.CheckConstraint("rpm_limit IS NULL OR rpm_limit >= 0", name="ck_uqp_rpm_nonneg"),
            sa.CheckConstraint(
                "daily_token_budget IS NULL OR daily_token_budget >= 0",
                name="ck_uqp_daily_tokens_nonneg",
            ),
            sa.CheckConstraint(
                "max_payload_bytes IS NULL OR max_payload_bytes >= 1024",
                name="ck_uqp_max_payload_min",
            ),
        )

    # 4. public.user_quota_usage_daily (persistent counters surviving Gunicorn restarts)
    if "user_quota_usage_daily" not in existing_tables:
        op.create_table(
            "user_quota_usage_daily",
            sa.Column(
                "user_id",
                sa.String(length=64),
                sa.ForeignKey("users.id", ondelete="CASCADE"),
                primary_key=True,
            ),
            sa.Column("usage_date_utc", sa.Date(), primary_key=True),
            sa.Column("requests_count", sa.Integer(), nullable=False, server_default="0"),
            sa.Column(
                "prompt_tokens_used",
                sa.BigInteger().with_variant(sa.Integer(), "sqlite"),
                nullable=False,
                server_default="0",
            ),
            sa.Column(
                "completion_tokens_used",
                sa.BigInteger().with_variant(sa.Integer(), "sqlite"),
                nullable=False,
                server_default="0",
            ),
            sa.Column(
                "total_tokens_used",
                sa.BigInteger().with_variant(sa.Integer(), "sqlite"),
                nullable=False,
                server_default="0",
            ),
            sa.Column("blocked_429_count", sa.Integer(), nullable=False, server_default="0"),
            sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()),
            sa.CheckConstraint("requests_count >= 0", name="ck_uqud_requests_nonneg"),
            sa.CheckConstraint("prompt_tokens_used >= 0", name="ck_uqud_prompt_tokens_nonneg"),
            sa.CheckConstraint("completion_tokens_used >= 0", name="ck_uqud_completion_tokens_nonneg"),
            sa.CheckConstraint("total_tokens_used >= 0", name="ck_uqud_total_tokens_nonneg"),
            sa.CheckConstraint("blocked_429_count >= 0", name="ck_uqud_blocked_nonneg"),
        )

    # 5. public.iam_approval_requests (four-eyes workflow)
    if "iam_approval_requests" not in existing_tables:
        op.create_table(
            "iam_approval_requests",
            sa.Column("id", sa.String(length=64), primary_key=True),
            sa.Column(
                "target_user_id",
                sa.String(length=64),
                sa.ForeignKey("users.id", ondelete="CASCADE"),
                nullable=False,
            ),
            sa.Column("requested_by", sa.String(length=64), nullable=False),
            sa.Column("approved_by", sa.String(length=64), nullable=True),
            sa.Column("action_type", sa.String(length=64), nullable=False),
            sa.Column(
                "payload_json",
                jsonb_col_type,
                nullable=False,
                server_default=_json_object_default(dialect_name),
            ),
            sa.Column("status", sa.String(length=24), nullable=False, server_default="PENDING"),
            sa.Column("reason", sa.String(length=500), nullable=False),
            sa.Column("ticket_ref", sa.String(length=120), nullable=True),
            sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
            sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()),
            sa.Column("resolved_at", sa.DateTime(timezone=True), nullable=True),
            sa.CheckConstraint(
                f"status IN ({', '.join(_APPROVAL_STATUS_VALUES)})",
                name="ck_iam_approval_status",
            ),
            sa.CheckConstraint(
                "approved_by IS NULL OR approved_by <> requested_by",
                name="ck_iam_approval_four_eyes",
            ),
        )
    inspector = sa.inspect(bind)
    if "iam_approval_requests" in set(inspector.get_table_names()):
        _ensure_index(
            inspector,
            "iam_approval_requests",
            "ix_iam_approvals_status_expires",
            ["status", "expires_at"],
            unique=False,
        )
        _ensure_index(
            inspector,
            "iam_approval_requests",
            "ix_iam_approvals_target_user",
            ["target_user_id", "created_at"],
            unique=False,
        )

    # 6. public.user_security_notes (operational tags/notes; strictly no G2 social scoring)
    if "user_security_notes" not in existing_tables:
        op.create_table(
            "user_security_notes",
            sa.Column("id", sa.String(length=64), primary_key=True),
            sa.Column(
                "user_id",
                sa.String(length=64),
                sa.ForeignKey("users.id", ondelete="CASCADE"),
                nullable=False,
            ),
            sa.Column("author_id", sa.String(length=64), nullable=False),
            sa.Column("tag", sa.String(length=64), nullable=True),
            sa.Column("note_text", sa.String(length=1000), nullable=False),
            sa.Column("created_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()),
        )
    inspector = sa.inspect(bind)
    if "user_security_notes" in set(inspector.get_table_names()):
        _ensure_index(
            inspector,
            "user_security_notes",
            "ix_user_security_notes_user_created",
            ["user_id", "created_at"],
            unique=False,
        )

    # 7. public.user_consent_records (GDPR consent trail)
    if "user_consent_records" not in existing_tables:
        op.create_table(
            "user_consent_records",
            sa.Column("id", sa.String(length=64), primary_key=True),
            sa.Column(
                "user_id",
                sa.String(length=64),
                sa.ForeignKey("users.id", ondelete="CASCADE"),
                nullable=False,
            ),
            sa.Column("policy_version", sa.String(length=64), nullable=False),
            sa.Column("consent_type", sa.String(length=64), nullable=False),
            sa.Column("granted", sa.Boolean(), nullable=False),
            sa.Column("recorded_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()),
        )
    inspector = sa.inspect(bind)
    if "user_consent_records" in set(inspector.get_table_names()):
        _ensure_index(
            inspector,
            "user_consent_records",
            "ix_user_consent_records_user_type",
            ["user_id", "consent_type", "recorded_at"],
            unique=False,
        )


def downgrade() -> None:
    bind = op.get_bind()
    dialect_name = bind.dialect.name
    inspector = sa.inspect(bind)
    existing_tables = set(inspector.get_table_names())

    # Drop new tables in reverse FK dependency order
    for table_name in (
        "user_consent_records",
        "user_security_notes",
        "iam_approval_requests",
        "user_quota_usage_daily",
        "user_quota_policies",
        "user_sessions",
    ):
        if table_name in existing_tables:
            op.drop_table(table_name)

    # Drop newly added columns, indexes, and constraints on public.users
    if "users" in existing_tables:
        user_idxs = {idx["name"] for idx in inspector.get_indexes("users")}
        for idx_name in ("ix_users_role_status", "ix_users_account_status"):
            if idx_name in user_idxs:
                op.drop_index(idx_name, table_name="users")

        if dialect_name == "postgresql":
            existing_checks = {cc["name"] for cc in inspector.get_check_constraints("users")}
            for ck_name in (
                "ck_users_failed_login_nonneg",
                "ck_users_token_version_positive",
                "ck_users_account_status",
            ):
                if ck_name in existing_checks:
                    op.drop_constraint(ck_name, "users", type_="check")

        user_cols = {c["name"] for c in inspector.get_columns("users")}
        for col_name in (
            "updated_at",
            "anonymized_at",
            "capability_scopes",
            "status_reason",
            "last_login_at",
            "locked_until",
            "failed_login_count",
            "token_version",
            "account_status",
        ):
            if col_name in user_cols:
                op.drop_column("users", col_name)
