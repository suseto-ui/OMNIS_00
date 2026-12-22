"""
OMNIS v4.5.0-GA — Pydantic v2 schémata pro IAM, správu účtů, relací, kvót,
four-eyes schvalování a GDPR workflow.

Bezpečnostní invarianty:
- Všechny vstupní i výstupní modely mají `extra="forbid"` a `str_strip_whitespace=True`.
- Žádný výstupní model neobsahuje `hashed_password`, `jti_hash`, `refresh_token_hash` ani klíče ze `secret_vault`.
- E-maily a IP adresy jsou v administrativních přehledech maskovány (G4 PII ochrana).
"""

from __future__ import annotations

import ipaddress
import re
from datetime import date, datetime, timezone
from enum import Enum
from typing import Any, Dict, List, Literal, Optional

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

DEFAULT_ROLE_RPM_LIMITS: Dict[str, int] = {
    "STANDARD_USER": 20,
    "AUDITOR": 40,
    "ADMIN_OPERATOR": 60,
}

DEFAULT_ROLE_DAILY_TOKEN_BUDGETS: Dict[str, int] = {
    "STANDARD_USER": 200_000,
    "AUDITOR": 500_000,
    "ADMIN_OPERATOR": 2_000_000,
}

_EMAIL_RE = re.compile(r"[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}")
_IPV4_RE = re.compile(r"\b(?:\d{1,3}\.){3}\d{1,3}\b")
_SECRET_TOKEN_RE = re.compile(
    r"(?:Bearer\s+[A-Za-z0-9\-._~+/]+=*|AIza[A-Za-z0-9\-_]{20,}|gsk_[A-Za-z0-9]{20,}|sk-[A-Za-z0-9\-_]{16,})",
    re.IGNORECASE,
)


class AccountStatus(str, Enum):
    PENDING_VERIFICATION = "PENDING_VERIFICATION"
    ACTIVE = "ACTIVE"
    SUSPENDED = "SUSPENDED"
    LOCKED_SECURITY = "LOCKED_SECURITY"
    OFFBOARDING = "OFFBOARDING"
    DELETED_TOMBSTONE = "DELETED_TOMBSTONE"


class UserRole(str, Enum):
    STANDARD_USER = "STANDARD_USER"
    AUDITOR = "AUDITOR"
    ADMIN_OPERATOR = "ADMIN_OPERATOR"


class CapabilityScope(str, Enum):
    VAULT_READ_STATUS = "vault:read_status"
    VAULT_ROTATE_KEYS = "vault:rotate_keys"
    USERS_READ_DIRECTORY = "users:read_directory"
    USERS_SUSPEND = "users:suspend"
    USERS_QUOTA_OVERRIDE = "users:quota_override"
    BREAKER_OVERRIDE_HALF_OPEN = "breaker:override_half_open"
    AUDIT_EXPORT_LEDGER = "audit:export_ledger"
    CONFIG_EDIT_PROMPT_POLICIES = "config:edit_prompt_policies"
    CONFIG_TOGGLE_FLAGS = "config:toggle_flags"


class ApprovalActionType(str, Enum):
    PROMOTE_TO_ADMIN = "PROMOTE_TO_ADMIN"
    REACTIVATE_ADMIN = "REACTIVATE_ADMIN"
    UNLOCK_ADMIN_SECURITY = "UNLOCK_ADMIN_SECURITY"
    ROLE_CHANGE = "ROLE_CHANGE"
    GDPR_ERASE_ADMIN = "GDPR_ERASE_ADMIN"


class ApprovalStatus(str, Enum):
    PENDING = "PENDING"
    APPROVED = "APPROVED"
    REJECTED = "REJECTED"
    EXPIRED = "EXPIRED"
    CANCELLED = "CANCELLED"


class SecurityNoteTag(str, Enum):
    BETA_TESTER = "BETA_TESTER"
    PRIORITY_QUOTA = "PRIORITY_QUOTA"
    SECURITY_REVIEW = "SECURITY_REVIEW"
    SUPPORT_ESCALATION = "SUPPORT_ESCALATION"
    MIGRATION_WATCH = "MIGRATION_WATCH"


ALLOWED_STATUS_TRANSITIONS: Dict[AccountStatus, set[AccountStatus]] = {
    AccountStatus.PENDING_VERIFICATION: {
        AccountStatus.ACTIVE,
        AccountStatus.SUSPENDED,
        AccountStatus.LOCKED_SECURITY,
        AccountStatus.OFFBOARDING,
    },
    AccountStatus.ACTIVE: {
        AccountStatus.SUSPENDED,
        AccountStatus.LOCKED_SECURITY,
        AccountStatus.OFFBOARDING,
    },
    AccountStatus.SUSPENDED: {
        AccountStatus.ACTIVE,
        AccountStatus.LOCKED_SECURITY,
        AccountStatus.OFFBOARDING,
    },
    AccountStatus.LOCKED_SECURITY: {
        AccountStatus.ACTIVE,
        AccountStatus.SUSPENDED,
        AccountStatus.OFFBOARDING,
    },
    AccountStatus.OFFBOARDING: {
        AccountStatus.DELETED_TOMBSTONE,
        AccountStatus.ACTIVE,
    },
    AccountStatus.DELETED_TOMBSTONE: set(),
}


def mask_email(raw_email: Optional[str]) -> str:
    """Maskuje e-mail do tvaru `a***@d***.tld` (G4 PII minimalizace)."""
    if not raw_email or "@" not in raw_email:
        return "[REDACTED_PII]"
    local, _, domain = raw_email.strip().partition("@")
    local_masked = f"{local[0]}***" if local else "***"
    if "." in domain:
        host, _, tld = domain.rpartition(".")
        host_masked = f"{host[0]}***" if host else "***"
        return f"{local_masked}@{host_masked}.{tld}"
    return f"{local_masked}@***"


def mask_ip(raw_ip: Optional[str]) -> Optional[str]:
    """Maskuje IPv4 na /24 nebo IPv6 na /48 prefix."""
    if not raw_ip:
        return None
    cleaned = raw_ip.strip()
    if not cleaned or cleaned.lower() == "unknown":
        return "unknown"
    try:
        addr = ipaddress.ip_address(cleaned)
        if isinstance(addr, ipaddress.IPv4Address):
            parts = str(addr).split(".")
            return f"{parts[0]}.{parts[1]}.{parts[2]}.0/24"
        net = ipaddress.IPv6Network(f"{addr}/48", strict=False)
        return str(net)
    except ValueError:
        return "[REDACTED_PII]"


def redact_sensitive_text(value: Optional[str]) -> str:
    """Odstraní e-maily, IPv4 adresy a případné tokeny/API klíče ze stringu."""
    if not value:
        return ""
    redacted = _SECRET_TOKEN_RE.sub("[REDACTED_KEY]", value)
    redacted = _EMAIL_RE.sub("[REDACTED_PII]", redacted)
    redacted = _IPV4_RE.sub("[REDACTED_PII]", redacted)
    return redacted


def _ensure_utc(dt: Optional[datetime]) -> Optional[datetime]:
    if dt is None:
        return None
    if dt.tzinfo is None:
        return dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc)


class _StrictInputModel(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)


class _StrictOutputModel(BaseModel):
    model_config = ConfigDict(extra="forbid", from_attributes=True, str_strip_whitespace=True)


class StepUpMixin(_StrictInputModel):
    """Vyžaduje heslo nebo časově omezený step-up token pro kritické IAM mutace."""

    step_up_password: Optional[str] = Field(default=None, min_length=1, max_length=256)
    step_up_reauth_token: Optional[str] = Field(default=None, min_length=16, max_length=512)

    @property
    def has_step_up(self) -> bool:
        return bool((self.step_up_password and self.step_up_password.strip()) or self.step_up_reauth_token)


class AdminUserFilterParams(_StrictInputModel):
    status: Optional[AccountStatus] = None
    role: Optional[UserRole] = None
    search: Optional[str] = Field(default=None, max_length=120)
    app_version_lt: Optional[int] = Field(default=None, ge=1, le=1_000_000)
    quota_usage_gte_pct: Optional[float] = Field(default=None, ge=0.0, le=100.0)
    auth_provider: Optional[Literal["local", "google", "all"]] = "all"
    page: int = Field(default=1, ge=1, le=10_000)
    page_size: int = Field(default=25, ge=1, le=200)


class AdminUserSummary(_StrictOutputModel):
    id: str
    username: str
    email_masked: str
    role: UserRole
    account_status: AccountStatus
    is_active: bool
    is_approved: bool
    auth_provider: Literal["local", "google", "hybrid"]
    token_version: int
    failed_login_count: int
    locked_until: Optional[datetime] = None
    last_login_at: Optional[datetime] = None
    capability_scopes: List[CapabilityScope] = Field(default_factory=list)
    active_sessions_count: int = 0
    quota_usage_pct: float = 0.0
    created_at: Optional[datetime] = None
    updated_at: Optional[datetime] = None


class UserSessionResponse(_StrictOutputModel):
    id: str
    user_id: str
    device_label: Optional[str] = None
    platform: str
    app_version_code: Optional[int] = None
    ip_masked: Optional[str] = None
    user_agent_short: Optional[str] = None
    created_at: datetime
    last_seen_at: datetime
    expires_at: datetime
    revoked_at: Optional[datetime] = None
    revoked_by: Optional[str] = None
    revoked_reason: Optional[str] = None
    is_active: bool = True


class UserQuotaStatusResponse(_StrictOutputModel):
    user_id: str
    usage_date_utc: date
    role_default_rpm_limit: int
    role_default_daily_token_budget: int
    override_rpm_limit: Optional[int] = None
    override_daily_token_budget: Optional[int] = None
    effective_rpm_limit: int
    effective_daily_token_budget: int
    max_payload_bytes: Optional[int] = None
    allowed_models: Optional[List[str]] = None
    boost_expires_at: Optional[datetime] = None
    reason: Optional[str] = None
    requests_count: int = 0
    prompt_tokens_used: int = 0
    completion_tokens_used: int = 0
    total_tokens_used: int = 0
    blocked_429_count: int = 0
    usage_pct: float = 0.0
    updated_at: Optional[datetime] = None


class SecurityNoteResponse(_StrictOutputModel):
    id: str
    user_id: str
    author_id: str
    tag: Optional[SecurityNoteTag] = None
    note_text: str
    created_at: datetime


class AuditSnippetResponse(_StrictOutputModel):
    seq_id: int
    entry_id: str
    tier: str
    override_active: bool
    commitment_hash: str
    payload_summary: Dict[str, Any] = Field(default_factory=dict)
    created_at: datetime


class AdminUserDetailResponse(_StrictOutputModel):
    summary: AdminUserSummary
    status_reason: Optional[str] = None
    anonymized_at: Optional[datetime] = None
    profile_preferences_keys: List[str] = Field(default_factory=list)
    quota: UserQuotaStatusResponse
    sessions: List[UserSessionResponse] = Field(default_factory=list)
    notes: List[SecurityNoteResponse] = Field(default_factory=list)
    recent_audit_events: List[AuditSnippetResponse] = Field(default_factory=list)


class AdminUserPageResponse(_StrictOutputModel):
    items: List[AdminUserSummary]
    total: int
    page: int
    page_size: int
    has_next: bool


class UserStatusUpdateRequest(StepUpMixin):
    target_status: AccountStatus
    reason: str = Field(..., min_length=8, max_length=500)
    ticket_ref: Optional[str] = Field(default=None, max_length=120)
    revoke_sessions: bool = True


class UserRoleUpdateRequest(StepUpMixin):
    new_role: UserRole
    reason: str = Field(..., min_length=8, max_length=500)
    ticket_ref: Optional[str] = Field(default=None, max_length=120)


class UserScopesUpdateRequest(_StrictInputModel):
    capability_scopes: List[CapabilityScope] = Field(default_factory=list, max_length=20)
    reason: str = Field(..., min_length=8, max_length=500)

    @field_validator("capability_scopes")
    @classmethod
    def _deduplicate_scopes(cls, v: List[CapabilityScope]) -> List[CapabilityScope]:
        seen: List[CapabilityScope] = []
        for scope in v:
            if scope not in seen:
                seen.append(scope)
        return seen


class UserQuotaUpdateRequest(StepUpMixin):
    rpm_limit: Optional[int] = Field(default=None, ge=0, le=10_000)
    daily_token_budget: Optional[int] = Field(default=None, ge=0, le=500_000_000)
    max_payload_bytes: Optional[int] = Field(default=None, ge=1024, le=50_000_000)
    allowed_models: Optional[List[str]] = Field(default=None, max_length=32)
    boost_expires_at: Optional[datetime] = None
    reason: str = Field(..., min_length=8, max_length=500)

    @field_validator("boost_expires_at")
    @classmethod
    def _validate_future_utc(cls, v: Optional[datetime]) -> Optional[datetime]:
        if v is None:
            return None
        utc_val = _ensure_utc(v)
        assert utc_val is not None
        if utc_val <= datetime.now(timezone.utc):
            raise ValueError("boost_expires_at musí být budoucí UTC časové razítko.")
        return utc_val

    @field_validator("allowed_models")
    @classmethod
    def _clean_allowed_models(cls, v: Optional[List[str]]) -> Optional[List[str]]:
        if v is None:
            return None
        cleaned: List[str] = []
        for item in v:
            model_name = item.strip()
            if not model_name or len(model_name) > 128:
                raise ValueError("Neplatný identifikátor modelu.")
            if model_name not in cleaned:
                cleaned.append(model_name)
        return cleaned

    @model_validator(mode="after")
    def _require_step_up_for_zero_quota(self) -> "UserQuotaUpdateRequest":
        if (self.rpm_limit == 0 or self.daily_token_budget == 0) and not self.has_step_up:
            raise ValueError("Nastavení kvóty na 0 vyžaduje step_up_password nebo step_up_reauth_token.")
        return self


class QuotaResetDailyRequest(_StrictInputModel):
    reason: str = Field(..., min_length=8, max_length=500)


class SessionRevokeRequest(_StrictInputModel):
    reason: str = Field(..., min_length=8, max_length=500)


class KillAllSessionsRequest(StepUpMixin):
    reason: str = Field(..., min_length=8, max_length=500)
    zero_daily_quota: bool = False


class BulkActionDryRunRequest(_StrictInputModel):
    action: Literal["RESET_DAILY_QUOTAS", "KILL_SESSIONS_BELOW_VERSION", "SUSPEND_USERS"]
    target_user_ids: Optional[List[str]] = Field(default=None, min_length=1, max_length=500)
    min_supported_version_code: Optional[int] = Field(default=None, ge=1, le=1_000_000)
    reason: str = Field(..., min_length=8, max_length=500)

    @model_validator(mode="after")
    def _validate_selector(self) -> "BulkActionDryRunRequest":
        if self.action == "KILL_SESSIONS_BELOW_VERSION" and self.min_supported_version_code is None:
            raise ValueError("KILL_SESSIONS_BELOW_VERSION vyžaduje min_supported_version_code.")
        if self.action in ("RESET_DAILY_QUOTAS", "SUSPEND_USERS") and not self.target_user_ids:
            raise ValueError("Zadaná hromadná akce vyžaduje ne-prázdný seznam target_user_ids.")
        return self


class BulkActionPreviewResponse(_StrictOutputModel):
    action: str
    preview_token: str
    selection_sha256: str
    target_count: int
    protected_skipped_ids: List[str] = Field(default_factory=list)
    sample_target_ids: List[str] = Field(default_factory=list)
    expires_at: datetime


class BulkActionCommitRequest(StepUpMixin):
    action: Literal["RESET_DAILY_QUOTAS", "KILL_SESSIONS_BELOW_VERSION", "SUSPEND_USERS"]
    preview_token: str = Field(..., min_length=32, max_length=128)
    selection_sha256: str = Field(..., min_length=64, max_length=64)
    target_user_ids: Optional[List[str]] = Field(default=None, max_length=500)
    min_supported_version_code: Optional[int] = Field(default=None, ge=1, le=1_000_000)
    reason: str = Field(..., min_length=8, max_length=500)


class ApprovalRequestCreate(_StrictInputModel):
    target_user_id: str = Field(..., min_length=1, max_length=64)
    action_type: ApprovalActionType
    payload_json: Dict[str, Any] = Field(default_factory=dict)
    reason: str = Field(..., min_length=8, max_length=500)
    ticket_ref: Optional[str] = Field(default=None, max_length=120)
    ttl_hours: int = Field(default=24, ge=1, le=168)


class ApprovalDecisionRequest(StepUpMixin):
    decision_note: str = Field(..., min_length=8, max_length=500)


class ApprovalRequestResponse(_StrictOutputModel):
    id: str
    target_user_id: str
    requested_by: str
    approved_by: Optional[str] = None
    action_type: ApprovalActionType
    payload_json: Dict[str, Any] = Field(default_factory=dict)
    status: ApprovalStatus
    reason: str
    ticket_ref: Optional[str] = None
    expires_at: datetime
    created_at: datetime
    resolved_at: Optional[datetime] = None


class SecurityNoteCreateRequest(_StrictInputModel):
    tag: Optional[SecurityNoteTag] = None
    note_text: str = Field(..., min_length=4, max_length=1000)


class GdprExportResponse(_StrictOutputModel):
    gdpr_article: str = "15"
    exported_at_utc: datetime
    user: Dict[str, Any]
    profile: Dict[str, Any]
    sessions: List[UserSessionResponse] = Field(default_factory=list)
    quota_policy: Optional[Dict[str, Any]] = None
    consents: List[Dict[str, Any]] = Field(default_factory=list)
    conversations: List[Dict[str, Any]] = Field(default_factory=list)
    messages_count: int = 0
    goals: List[Dict[str, Any]] = Field(default_factory=list)
    audit_ledger_commitments: List[Dict[str, Any]] = Field(default_factory=list)


class GdprEraseRequest(StepUpMixin):
    reason: str = Field(..., min_length=8, max_length=500)
    ticket_ref: Optional[str] = Field(default=None, max_length=120)
    confirm_tombstone: Literal[True]


class IncidentLockdownRequest(StepUpMixin):
    reason: str = Field(..., min_length=8, max_length=500)
    ticket_ref: Optional[str] = Field(default=None, max_length=120)


class IamActionResultResponse(_StrictOutputModel):
    status: str
    action: str
    target_user_id: str
    approval_required: bool = False
    approval_request_id: Optional[str] = None
    token_version: Optional[int] = None
    revoked_sessions_count: int = 0
    vault_rotation_recommended: bool = False
    audit_commitment_hash: Optional[str] = None
    details: Dict[str, Any] = Field(default_factory=dict)
