-- ==============================================================================
-- OMNIS v4.5.0-GA — Reference Read-Only SQL DDL Summary for Migration 0004
-- Mirrors: alembic/versions/0004_iam_users_sessions_quotas.py
-- Target: PostgreSQL 17 (public schema, users.id VARCHAR(64))
-- Note: Least-privilege grants preserve append-only protection on zk_audit_ledger.
-- ==============================================================================

ALTER TABLE public.users
    ADD COLUMN IF NOT EXISTS account_status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    ADD COLUMN IF NOT EXISTS token_version INTEGER NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS failed_login_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS locked_until TIMESTAMPTZ NULL,
    ADD COLUMN IF NOT EXISTS last_login_at TIMESTAMPTZ NULL,
    ADD COLUMN IF NOT EXISTS status_reason VARCHAR(500) NULL,
    ADD COLUMN IF NOT EXISTS capability_scopes JSONB NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN IF NOT EXISTS anonymized_at TIMESTAMPTZ NULL,
    ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT now();

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_users_account_status') THEN
        ALTER TABLE public.users
            ADD CONSTRAINT ck_users_account_status
            CHECK (account_status IN ('PENDING_VERIFICATION', 'ACTIVE', 'SUSPENDED', 'LOCKED_SECURITY', 'OFFBOARDING', 'DELETED_TOMBSTONE'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_users_token_version_positive') THEN
        ALTER TABLE public.users
            ADD CONSTRAINT ck_users_token_version_positive CHECK (token_version >= 1);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_users_failed_login_nonneg') THEN
        ALTER TABLE public.users
            ADD CONSTRAINT ck_users_failed_login_nonneg CHECK (failed_login_count >= 0);
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS ix_users_account_status ON public.users (account_status);
CREATE INDEX IF NOT EXISTS ix_users_role_status ON public.users (role, account_status);

UPDATE public.users SET account_status = 'SUSPENDED' WHERE is_active IS FALSE;
UPDATE public.users SET account_status = 'PENDING_VERIFICATION' WHERE is_active IS TRUE AND is_approved IS FALSE;

CREATE TABLE IF NOT EXISTS public.user_sessions (
    id VARCHAR(64) PRIMARY KEY,
    user_id VARCHAR(64) NOT NULL REFERENCES public.users(id) ON DELETE CASCADE,
    jti_hash CHAR(64) NOT NULL UNIQUE,
    refresh_token_hash CHAR(64) NULL UNIQUE,
    device_label VARCHAR(120) NULL,
    platform VARCHAR(32) NOT NULL DEFAULT 'android',
    app_version_code INTEGER NULL,
    ip_masked VARCHAR(64) NULL,
    user_agent_short VARCHAR(160) NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ NULL,
    revoked_by VARCHAR(64) NULL,
    revoked_reason VARCHAR(255) NULL
);

CREATE INDEX IF NOT EXISTS ix_user_sessions_user_revoked
    ON public.user_sessions (user_id, revoked_at);

CREATE INDEX IF NOT EXISTS ix_user_sessions_active_user_expires
    ON public.user_sessions (user_id, expires_at)
    WHERE revoked_at IS NULL;

CREATE TABLE IF NOT EXISTS public.user_quota_policies (
    user_id VARCHAR(64) PRIMARY KEY REFERENCES public.users(id) ON DELETE CASCADE,
    rpm_limit INTEGER NULL CHECK (rpm_limit IS NULL OR rpm_limit >= 0),
    daily_token_budget BIGINT NULL CHECK (daily_token_budget IS NULL OR daily_token_budget >= 0),
    max_payload_bytes INTEGER NULL CHECK (max_payload_bytes IS NULL OR max_payload_bytes >= 1024),
    allowed_models_json JSONB NULL,
    boost_expires_at TIMESTAMPTZ NULL,
    reason VARCHAR(500) NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS public.user_quota_usage_daily (
    user_id VARCHAR(64) NOT NULL REFERENCES public.users(id) ON DELETE CASCADE,
    usage_date_utc DATE NOT NULL,
    requests_count INTEGER NOT NULL DEFAULT 0 CHECK (requests_count >= 0),
    prompt_tokens_used BIGINT NOT NULL DEFAULT 0 CHECK (prompt_tokens_used >= 0),
    completion_tokens_used BIGINT NOT NULL DEFAULT 0 CHECK (completion_tokens_used >= 0),
    total_tokens_used BIGINT NOT NULL DEFAULT 0 CHECK (total_tokens_used >= 0),
    blocked_429_count INTEGER NOT NULL DEFAULT 0 CHECK (blocked_429_count >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, usage_date_utc)
);

CREATE TABLE IF NOT EXISTS public.iam_approval_requests (
    id VARCHAR(64) PRIMARY KEY,
    target_user_id VARCHAR(64) NOT NULL REFERENCES public.users(id) ON DELETE CASCADE,
    requested_by VARCHAR(64) NOT NULL,
    approved_by VARCHAR(64) NULL,
    action_type VARCHAR(64) NOT NULL,
    payload_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    status VARCHAR(24) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED', 'CANCELLED')),
    reason VARCHAR(500) NOT NULL,
    ticket_ref VARCHAR(120) NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    resolved_at TIMESTAMPTZ NULL,
    CONSTRAINT ck_iam_approval_four_eyes CHECK (approved_by IS NULL OR approved_by <> requested_by)
);

CREATE INDEX IF NOT EXISTS ix_iam_approvals_status_expires
    ON public.iam_approval_requests (status, expires_at);

CREATE INDEX IF NOT EXISTS ix_iam_approvals_target_user
    ON public.iam_approval_requests (target_user_id, created_at);

CREATE TABLE IF NOT EXISTS public.user_security_notes (
    id VARCHAR(64) PRIMARY KEY,
    user_id VARCHAR(64) NOT NULL REFERENCES public.users(id) ON DELETE CASCADE,
    author_id VARCHAR(64) NOT NULL,
    tag VARCHAR(64) NULL,
    note_text VARCHAR(1000) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS ix_user_security_notes_user_created
    ON public.user_security_notes (user_id, created_at);

CREATE TABLE IF NOT EXISTS public.user_consent_records (
    id VARCHAR(64) PRIMARY KEY,
    user_id VARCHAR(64) NOT NULL REFERENCES public.users(id) ON DELETE CASCADE,
    policy_version VARCHAR(64) NOT NULL,
    consent_type VARCHAR(64) NOT NULL,
    granted BOOLEAN NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS ix_user_consent_records_user_type
    ON public.user_consent_records (user_id, consent_type, recorded_at);

-- Least-privilege grants for application runtime role
GRANT SELECT, INSERT, UPDATE, DELETE ON
    public.user_sessions,
    public.user_quota_policies,
    public.user_quota_usage_daily,
    public.iam_approval_requests,
    public.user_security_notes,
    public.user_consent_records
TO omnis_app_rw;

-- zk_audit_ledger remains strictly append-only (no UPDATE, DELETE, or TRUNCATE)
REVOKE UPDATE, DELETE, TRUNCATE ON public.zk_audit_ledger FROM omnis_app_rw;
GRANT SELECT, INSERT ON public.zk_audit_ledger TO omnis_app_rw;
GRANT SELECT, INSERT ON public.zk_audit_ledger TO omnis_audit_append;
