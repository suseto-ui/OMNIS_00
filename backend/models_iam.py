"""
OMNIS v4.5.0-GA — SQLAlchemy 2.0 ORM modely pro IAM, relace, perzistentní kvóty,
four-eyes schvalování, provozní poznámky a GDPR souhlasy.

1:1 parita s migrací `alembic/versions/0004_iam_users_sessions_quotas.py`.
"""

from __future__ import annotations

import uuid
from datetime import date, datetime
from typing import Any, Dict, List, Optional

from sqlalchemy import (
    BigInteger,
    Boolean,
    CHAR,
    CheckConstraint,
    Date,
    DateTime,
    ForeignKey,
    Index,
    Integer,
    JSON,
    String,
    Text,
    func,
    text,
)
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import Mapped, mapped_column

from backend.models import Base


def _jsonb_variant():
    return JSON().with_variant(JSONB(astext_type=Text()), "postgresql")


def _bigint_variant():
    return BigInteger().with_variant(Integer(), "sqlite")


class UserSession(Base):
    """Aktivní nebo revokovaná JWT/refresh relace (ukládá pouze SHA-256 hashe)."""

    __tablename__ = "user_sessions"
    __table_args__ = (
        Index("ix_user_sessions_user_revoked", "user_id", "revoked_at"),
        Index(
            "ix_user_sessions_active_user_expires",
            "user_id",
            "expires_at",
            postgresql_where=text("revoked_at IS NULL"),
            sqlite_where=text("revoked_at IS NULL"),
        ),
    )

    id: Mapped[str] = mapped_column(String(64), primary_key=True, default=lambda: str(uuid.uuid4()))
    user_id: Mapped[str] = mapped_column(
        String(64),
        ForeignKey("users.id", ondelete="CASCADE"),
        nullable=False,
    )
    jti_hash: Mapped[str] = mapped_column(CHAR(64), unique=True, nullable=False)
    refresh_token_hash: Mapped[Optional[str]] = mapped_column(CHAR(64), unique=True, nullable=True)
    device_label: Mapped[Optional[str]] = mapped_column(String(120), nullable=True)
    platform: Mapped[str] = mapped_column(String(32), nullable=False, default="android", server_default="android")
    app_version_code: Mapped[Optional[int]] = mapped_column(Integer, nullable=True)
    ip_masked: Mapped[Optional[str]] = mapped_column(String(64), nullable=True)
    user_agent_short: Mapped[Optional[str]] = mapped_column(String(160), nullable=True)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        nullable=False,
        server_default=func.now(),
    )
    last_seen_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        nullable=False,
        server_default=func.now(),
    )
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    revoked_at: Mapped[Optional[datetime]] = mapped_column(DateTime(timezone=True), nullable=True)
    revoked_by: Mapped[Optional[str]] = mapped_column(String(64), nullable=True)
    revoked_reason: Mapped[Optional[str]] = mapped_column(String(255), nullable=True)


class UserQuotaPolicy(Base):
    """Per-user override limity (RPM, denní tokenový rozpočet, velikost payloadu, modely)."""

    __tablename__ = "user_quota_policies"
    __table_args__ = (
        CheckConstraint("rpm_limit IS NULL OR rpm_limit >= 0", name="ck_uqp_rpm_nonneg"),
        CheckConstraint(
            "daily_token_budget IS NULL OR daily_token_budget >= 0",
            name="ck_uqp_daily_tokens_nonneg",
        ),
        CheckConstraint(
            "max_payload_bytes IS NULL OR max_payload_bytes >= 1024",
            name="ck_uqp_max_payload_min",
        ),
    )

    user_id: Mapped[str] = mapped_column(
        String(64),
        ForeignKey("users.id", ondelete="CASCADE"),
        primary_key=True,
    )
    rpm_limit: Mapped[Optional[int]] = mapped_column(Integer, nullable=True)
    daily_token_budget: Mapped[Optional[int]] = mapped_column(_bigint_variant(), nullable=True)
    max_payload_bytes: Mapped[Optional[int]] = mapped_column(Integer, nullable=True)
    allowed_models_json: Mapped[Optional[List[str]]] = mapped_column(_jsonb_variant(), nullable=True)
    boost_expires_at: Mapped[Optional[datetime]] = mapped_column(DateTime(timezone=True), nullable=True)
    reason: Mapped[str] = mapped_column(String(500), nullable=False)
    updated_by: Mapped[str] = mapped_column(String(64), nullable=False)
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        nullable=False,
        server_default=func.now(),
        onupdate=func.now(),
    )


class UserQuotaUsageDaily(Base):
    """Perzistentní denní čítače spotřeby přežívající restart Gunicorn procesu."""

    __tablename__ = "user_quota_usage_daily"
    __table_args__ = (
        CheckConstraint("requests_count >= 0", name="ck_uqud_requests_nonneg"),
        CheckConstraint("prompt_tokens_used >= 0", name="ck_uqud_prompt_tokens_nonneg"),
        CheckConstraint("completion_tokens_used >= 0", name="ck_uqud_completion_tokens_nonneg"),
        CheckConstraint("total_tokens_used >= 0", name="ck_uqud_total_tokens_nonneg"),
        CheckConstraint("blocked_429_count >= 0", name="ck_uqud_blocked_nonneg"),
    )

    user_id: Mapped[str] = mapped_column(
        String(64),
        ForeignKey("users.id", ondelete="CASCADE"),
        primary_key=True,
    )
    usage_date_utc: Mapped[date] = mapped_column(Date, primary_key=True)
    requests_count: Mapped[int] = mapped_column(Integer, nullable=False, default=0, server_default="0")
    prompt_tokens_used: Mapped[int] = mapped_column(_bigint_variant(), nullable=False, default=0, server_default="0")
    completion_tokens_used: Mapped[int] = mapped_column(
        _bigint_variant(),
        nullable=False,
        default=0,
        server_default="0",
    )
    total_tokens_used: Mapped[int] = mapped_column(_bigint_variant(), nullable=False, default=0, server_default="0")
    blocked_429_count: Mapped[int] = mapped_column(Integer, nullable=False, default=0, server_default="0")
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        nullable=False,
        server_default=func.now(),
        onupdate=func.now(),
    )


class IamApprovalRequest(Base):
    """Four-eyes schvalovací fronta pro citlivé IAM operace."""

    __tablename__ = "iam_approval_requests"
    __table_args__ = (
        CheckConstraint(
            "status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED', 'CANCELLED')",
            name="ck_iam_approval_status",
        ),
        CheckConstraint(
            "approved_by IS NULL OR approved_by <> requested_by",
            name="ck_iam_approval_four_eyes",
        ),
        Index("ix_iam_approvals_status_expires", "status", "expires_at"),
        Index("ix_iam_approvals_target_user", "target_user_id", "created_at"),
    )

    id: Mapped[str] = mapped_column(String(64), primary_key=True, default=lambda: str(uuid.uuid4()))
    target_user_id: Mapped[str] = mapped_column(
        String(64),
        ForeignKey("users.id", ondelete="CASCADE"),
        nullable=False,
    )
    requested_by: Mapped[str] = mapped_column(String(64), nullable=False)
    approved_by: Mapped[Optional[str]] = mapped_column(String(64), nullable=True)
    action_type: Mapped[str] = mapped_column(String(64), nullable=False)
    payload_json: Mapped[Dict[str, Any]] = mapped_column(_jsonb_variant(), nullable=False, default=dict)
    status: Mapped[str] = mapped_column(String(24), nullable=False, default="PENDING", server_default="PENDING")
    reason: Mapped[str] = mapped_column(String(500), nullable=False)
    ticket_ref: Mapped[Optional[str]] = mapped_column(String(120), nullable=True)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        nullable=False,
        server_default=func.now(),
    )
    resolved_at: Mapped[Optional[datetime]] = mapped_column(DateTime(timezone=True), nullable=True)


class UserSecurityNote(Base):
    """Interní operátorské štítky a poznámky (nikdy G2 social scoring)."""

    __tablename__ = "user_security_notes"
    __table_args__ = (
        Index("ix_user_security_notes_user_created", "user_id", "created_at"),
    )

    id: Mapped[str] = mapped_column(String(64), primary_key=True, default=lambda: str(uuid.uuid4()))
    user_id: Mapped[str] = mapped_column(
        String(64),
        ForeignKey("users.id", ondelete="CASCADE"),
        nullable=False,
    )
    author_id: Mapped[str] = mapped_column(String(64), nullable=False)
    tag: Mapped[Optional[str]] = mapped_column(String(64), nullable=True)
    note_text: Mapped[str] = mapped_column(String(1000), nullable=False)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        nullable=False,
        server_default=func.now(),
    )


class UserConsentRecord(Base):
    """Záznam GDPR souhlasu uživatele s konkrétní verzí zásad."""

    __tablename__ = "user_consent_records"
    __table_args__ = (
        Index("ix_user_consent_records_user_type", "user_id", "consent_type", "recorded_at"),
    )

    id: Mapped[str] = mapped_column(String(64), primary_key=True, default=lambda: str(uuid.uuid4()))
    user_id: Mapped[str] = mapped_column(
        String(64),
        ForeignKey("users.id", ondelete="CASCADE"),
        nullable=False,
    )
    policy_version: Mapped[str] = mapped_column(String(64), nullable=False)
    consent_type: Mapped[str] = mapped_column(String(64), nullable=False)
    granted: Mapped[bool] = mapped_column(Boolean, nullable=False)
    recorded_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True),
        nullable=False,
        server_default=func.now(),
    )
