"""Add rate_limit_burst_buckets (UNLOGGED), daily_quota_usage (logged), and provider_breaker_state with LISTEN/NOTIFY.

Revision ID: 0006_rate_limit_and_breaker
Revises: 0005_orthogonal_8d_weights_and_deep_dive
Create Date: 2026-12-23 12:00:00.000000
"""

from __future__ import annotations

from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa

revision: str = "0006_rate_limit_and_breaker"
down_revision: Union[str, Sequence[str], None] = "0005_orthogonal_8d_weights_and_deep_dive"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None

BREAKER_NOTIFY_CHANNEL = "omnis_breaker_updated"
CANONICAL_PROVIDERS = ("groq", "gemini", "openrouter")


def upgrade() -> None:
    bind = op.get_bind()
    dialect_name = bind.dialect.name
    inspector = sa.inspect(bind)
    existing_tables = set(inspector.get_table_names())

    # 1. rate_limit_burst_buckets: UNLOGGED na PG17 (pouze krátkodobá 60s BURST okna, nikoli billing!)
    if "rate_limit_burst_buckets" not in existing_tables:
        if dialect_name == "postgresql":
            op.execute(
                """
                CREATE UNLOGGED TABLE IF NOT EXISTS public.rate_limit_burst_buckets (
                    bucket_key VARCHAR(160) NOT NULL,
                    window_start_epoch BIGINT NOT NULL,
                    hit_count INTEGER NOT NULL DEFAULT 0,
                    expires_at TIMESTAMPTZ NOT NULL,
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                    PRIMARY KEY (bucket_key, window_start_epoch)
                )
                """
            )
            op.execute(
                """
                CREATE INDEX IF NOT EXISTS ix_rl_burst_expires_at
                ON public.rate_limit_burst_buckets (expires_at)
                """
            )
        else:
            op.create_table(
                "rate_limit_burst_buckets",
                sa.Column("bucket_key", sa.String(length=160), nullable=False),
                sa.Column("window_start_epoch", sa.BigInteger(), nullable=False),
                sa.Column("hit_count", sa.Integer(), nullable=False, server_default="0"),
                sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
                sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
                sa.PrimaryKeyConstraint("bucket_key", "window_start_epoch"),
            )
            op.create_index(
                "ix_rl_burst_expires_at",
                "rate_limit_burst_buckets",
                ["expires_at"],
                unique=False,
            )

    # 2. daily_quota_usage: běžná LOGGED tabulka (odolná vůči crashi PG17 — denní kvóty a billing)
    if "daily_quota_usage" not in existing_tables:
        if dialect_name == "postgresql":
            op.execute(
                """
                CREATE TABLE IF NOT EXISTS public.daily_quota_usage (
                    user_id VARCHAR(128) NOT NULL,
                    usage_date_utc DATE NOT NULL,
                    requests_count INTEGER NOT NULL DEFAULT 0,
                    prompt_tokens_used BIGINT NOT NULL DEFAULT 0,
                    completion_tokens_used BIGINT NOT NULL DEFAULT 0,
                    total_tokens_used BIGINT NOT NULL DEFAULT 0,
                    cost_usd NUMERIC(14, 6) NOT NULL DEFAULT 0.000000,
                    blocked_429_count INTEGER NOT NULL DEFAULT 0,
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                    PRIMARY KEY (user_id, usage_date_utc)
                )
                """
            )
            op.execute(
                """
                CREATE INDEX IF NOT EXISTS ix_daily_quota_usage_date
                ON public.daily_quota_usage (usage_date_utc)
                """
            )
        else:
            op.create_table(
                "daily_quota_usage",
                sa.Column("user_id", sa.String(length=128), nullable=False),
                sa.Column("usage_date_utc", sa.Date(), nullable=False),
                sa.Column("requests_count", sa.Integer(), nullable=False, server_default="0"),
                sa.Column("prompt_tokens_used", sa.BigInteger(), nullable=False, server_default="0"),
                sa.Column("completion_tokens_used", sa.BigInteger(), nullable=False, server_default="0"),
                sa.Column("total_tokens_used", sa.BigInteger(), nullable=False, server_default="0"),
                sa.Column("cost_usd", sa.Numeric(14, 6), nullable=False, server_default="0.000000"),
                sa.Column("blocked_429_count", sa.Integer(), nullable=False, server_default="0"),
                sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
                sa.PrimaryKeyConstraint("user_id", "usage_date_utc"),
            )
            op.create_index(
                "ix_daily_quota_usage_date",
                "daily_quota_usage",
                ["usage_date_utc"],
                unique=False,
            )

    # 3. provider_breaker_state: sdílený stav jističů napříč Gunicorn workery s LISTEN/NOTIFY
    if "provider_breaker_state" not in existing_tables:
        if dialect_name == "postgresql":
            op.execute(
                """
                CREATE TABLE IF NOT EXISTS public.provider_breaker_state (
                    provider VARCHAR(32) PRIMARY KEY,
                    state VARCHAR(16) NOT NULL DEFAULT 'CLOSED',
                    failure_count INTEGER NOT NULL DEFAULT 0,
                    open_until_epoch DOUBLE PRECISION,
                    half_open_probe_owner VARCHAR(128),
                    half_open_probe_until_epoch DOUBLE PRECISION,
                    last_http_status INTEGER,
                    last_error_code VARCHAR(64),
                    retry_scope VARCHAR(16),
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
                    CONSTRAINT ck_provider_breaker_state_valid
                        CHECK (state IN ('CLOSED', 'OPEN', 'HALF_OPEN')),
                    CONSTRAINT ck_provider_breaker_retry_scope_valid
                        CHECK (retry_scope IS NULL OR retry_scope IN ('BURST', 'DAILY_QUOTA'))
                )
                """
            )
        else:
            op.create_table(
                "provider_breaker_state",
                sa.Column("provider", sa.String(length=32), nullable=False),
                sa.Column("state", sa.String(length=16), nullable=False, server_default="CLOSED"),
                sa.Column("failure_count", sa.Integer(), nullable=False, server_default="0"),
                sa.Column("open_until_epoch", sa.Float(), nullable=True),
                sa.Column("half_open_probe_owner", sa.String(length=128), nullable=True),
                sa.Column("half_open_probe_until_epoch", sa.Float(), nullable=True),
                sa.Column("last_http_status", sa.Integer(), nullable=True),
                sa.Column("last_error_code", sa.String(length=64), nullable=True),
                sa.Column("retry_scope", sa.String(length=16), nullable=True),
                sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
                sa.CheckConstraint(
                    "state IN ('CLOSED', 'OPEN', 'HALF_OPEN')",
                    name="ck_provider_breaker_state_valid",
                ),
                sa.CheckConstraint(
                    "retry_scope IS NULL OR retry_scope IN ('BURST', 'DAILY_QUOTA')",
                    name="ck_provider_breaker_retry_scope_valid",
                ),
                sa.PrimaryKeyConstraint("provider"),
            )

    if dialect_name == "postgresql":
        for provider in CANONICAL_PROVIDERS:
            op.execute(
                sa.text(
                    """
                    INSERT INTO public.provider_breaker_state (provider, state, failure_count, updated_at)
                    VALUES (:provider, 'CLOSED', 0, NOW())
                    ON CONFLICT (provider) DO NOTHING
                    """
                ).bindparams(provider=provider)
            )
        op.execute(
            f"""
            CREATE OR REPLACE FUNCTION public.notify_omnis_breaker_updated()
            RETURNS trigger
            LANGUAGE plpgsql
            AS $$
            BEGIN
                PERFORM pg_notify(
                    '{BREAKER_NOTIFY_CHANNEL}',
                    NEW.provider || ':' || NEW.state || ':' || COALESCE(NEW.open_until_epoch::text, '0')
                );
                RETURN NEW;
            END;
            $$;
            """
        )
        op.execute(
            """
            DROP TRIGGER IF EXISTS trg_provider_breaker_notify ON public.provider_breaker_state;
            CREATE TRIGGER trg_provider_breaker_notify
            AFTER INSERT OR UPDATE ON public.provider_breaker_state
            FOR EACH ROW
            EXECUTE FUNCTION public.notify_omnis_breaker_updated();
            """
        )
        op.execute(
            """
            DO $$
            BEGIN
                IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'omnis_app_rw') THEN
                    GRANT SELECT, INSERT, UPDATE, DELETE ON
                        public.rate_limit_burst_buckets,
                        public.daily_quota_usage,
                        public.provider_breaker_state
                    TO omnis_app_rw;
                END IF;
            END
            $$;
            """
        )


def downgrade() -> None:
    bind = op.get_bind()
    dialect_name = bind.dialect.name
    inspector = sa.inspect(bind)
    existing_tables = set(inspector.get_table_names())

    if dialect_name == "postgresql":
        op.execute("DROP TRIGGER IF EXISTS trg_provider_breaker_notify ON public.provider_breaker_state;")
        op.execute("DROP FUNCTION IF EXISTS public.notify_omnis_breaker_updated();")

    if "provider_breaker_state" in existing_tables:
        op.drop_table("provider_breaker_state")
    if "daily_quota_usage" in existing_tables:
        op.drop_index("ix_daily_quota_usage_date", table_name="daily_quota_usage")
        op.drop_table("daily_quota_usage")
    if "rate_limit_burst_buckets" in existing_tables:
        op.drop_index("ix_rl_burst_expires_at", table_name="rate_limit_burst_buckets")
        op.drop_table("rate_limit_burst_buckets")
