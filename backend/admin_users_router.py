"""
OMNIS v4.5.0-GA — Zero-Trust IAM & Account Governance Router (`backend/admin_users_router.py`)
Prefix: `/api/admin/iam`

Bezpečnostní invarianty:
- Zákaz M2M servisních API klíčů (`service-sync-client`) na všech IAM endpointech (HTTP 403).
- Pouze ověřený lidský JWT účtu `ADMIN_OPERATOR` s `account_status == "ACTIVE"`,
  platným `token_version` a nezrušenou `user_sessions` řádkou.
- Anti-Self-Lockout, Last-Admin ochrana (`SELECT ... FOR UPDATE`, HTTP 409) a Four-Eyes schvalování.
- Každá mutace zapisuje PII-redigovaný záznam do append-only `public.zk_audit_ledger` ve stejné DB transakci.
- GDPR výmaz provádí bezpečnou tombstone anonymizaci (`DELETED_TOMBSTONE`), nikdy tvrdé smazání auditovaného účtu.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import logging
import secrets
import threading
import uuid
from datetime import date, datetime, timedelta, timezone
from typing import Any, Dict, List, Optional, Tuple

from fastapi import APIRouter, Body, Depends, Header, HTTPException, Query, status
from jose import jwt
from sqlalchemy import func, or_, select, text
from sqlalchemy.ext.asyncio import AsyncSession

from backend.database import DatabaseUnavailableError, get_db, is_mock_session, set_pg_rls_context
from backend.models import Conversation, GoalRecord, Message, User, UserProfile, ZkAuditLedgerEntry
from backend.models_iam import (
    IamApprovalRequest,
    UserConsentRecord,
    UserQuotaPolicy,
    UserQuotaUsageDaily,
    UserSecurityNote,
    UserSession,
)
from backend.schemas.akge import CryptographicAuditCommitment
from backend.schemas.iam import (
    ALLOWED_STATUS_TRANSITIONS,
    DEFAULT_ROLE_DAILY_TOKEN_BUDGETS,
    DEFAULT_ROLE_RPM_LIMITS,
    AccountStatus,
    AdminUserDetailResponse,
    AdminUserPageResponse,
    AdminUserSummary,
    ApprovalActionType,
    ApprovalDecisionRequest,
    ApprovalRequestResponse,
    ApprovalStatus,
    AuditSnippetResponse,
    BulkActionCommitRequest,
    BulkActionDryRunRequest,
    BulkActionPreviewResponse,
    CapabilityScope,
    GdprEraseRequest,
    GdprExportResponse,
    IamActionResultResponse,
    IncidentLockdownRequest,
    KillAllSessionsRequest,
    QuotaResetDailyRequest,
    SecurityNoteCreateRequest,
    SecurityNoteResponse,
    SecurityNoteTag,
    SessionRevokeRequest,
    UserQuotaStatusResponse,
    UserQuotaUpdateRequest,
    UserRole,
    UserRoleUpdateRequest,
    UserScopesUpdateRequest,
    UserSessionResponse,
    UserStatusUpdateRequest,
    mask_email,
    redact_sensitive_text,
)
from backend.security.auth_utils import ALGORITHM, JWT_ISSUER, SECRET_KEY, decode_access_token, verify_password
from backend.security.gateway_guard import _candidate_service_keys, _matches_service_key
from backend.security.zk_ledger_service import ZkAuditLedgerService

logger = logging.getLogger("omnis.admin.iam")

router = APIRouter(prefix="/api/admin/iam", tags=["IAM & Account Governance"])

_BULK_PREVIEW_TTL = timedelta(minutes=10)
_MAX_BULK_TARGETS = 500
_bulk_lock = threading.RLock()
_bulk_previews: Dict[str, Dict[str, Any]] = {}


def _now_utc() -> datetime:
    return datetime.now(timezone.utc)


def _as_utc(dt: Optional[datetime]) -> Optional[datetime]:
    if dt is None:
        return None
    if dt.tzinfo is None:
        return dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc)


def _dialect_name(db: AsyncSession) -> str:
    bind = getattr(db, "bind", None)
    if bind is None and hasattr(db, "get_bind"):
        try:
            bind = db.get_bind()
        except Exception:
            bind = None
    return getattr(getattr(bind, "dialect", None), "name", "")


def _ensure_not_tombstoned(target: User) -> None:
    if _normalize_status(target) == AccountStatus.DELETED_TOMBSTONE:
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail="Účet byl již trvale anonymizován (DELETED_TOMBSTONE) a nelze jej dále měnit.",
        )


def _hash_token(raw_value: str) -> str:
    return hashlib.sha256(raw_value.encode("utf-8")).hexdigest()


def _normalize_status(user: User) -> AccountStatus:
    raw = str(getattr(user, "account_status", None) or "").strip().upper()
    try:
        return AccountStatus(raw)
    except ValueError:
        if not bool(user.is_active):
            return AccountStatus.SUSPENDED
        if not bool(user.is_approved):
            return AccountStatus.PENDING_VERIFICATION
        return AccountStatus.ACTIVE


def _normalize_role(raw_role: Optional[str]) -> UserRole:
    val = str(raw_role or "STANDARD_USER").strip().upper()
    try:
        return UserRole(val)
    except ValueError:
        return UserRole.STANDARD_USER


def _auth_provider_for(user: User) -> str:
    has_pw = bool(user.hashed_password)
    has_google = bool(user.google_id)
    if has_pw and has_google:
        return "hybrid"
    if has_google:
        return "google"
    return "local"


def _sanitize_scopes(raw: Any) -> List[CapabilityScope]:
    if not isinstance(raw, list):
        return []
    out: List[CapabilityScope] = []
    for item in raw:
        try:
            scope = CapabilityScope(str(item).strip())
            if scope not in out:
                out.append(scope)
        except ValueError:
            continue
    return out


def _redact_mapping(data: Dict[str, Any]) -> Dict[str, Any]:
    safe: Dict[str, Any] = {}
    for key, val in data.items():
        lowered = key.lower()
        if any(s in lowered for s in ("password", "secret", "token", "jti_hash", "refresh_token_hash", "api_key")):
            safe[key] = "[REDACTED_KEY]"
        elif "email" in lowered and isinstance(val, str):
            safe[key] = mask_email(val)
        elif isinstance(val, str):
            safe[key] = redact_sensitive_text(val)
        elif isinstance(val, dict):
            safe[key] = _redact_mapping(val)
        elif isinstance(val, list):
            safe[key] = [redact_sensitive_text(x) if isinstance(x, str) else x for x in val]
        else:
            safe[key] = val
    return safe


def _ensure_sql_db(db: AsyncSession) -> None:
    if is_mock_session(db):
        raise DatabaseUnavailableError(
            "IAM operace vyžadují aktivní SQL databázi; mock fallback je zakázán."
        )


def _prune_bulk_previews(now_utc: datetime) -> None:
    expired = [k for k, v in _bulk_previews.items() if v["expires_at"] <= now_utc]
    for k in expired:
        _bulk_previews.pop(k, None)


def reset_bulk_previews_for_tests() -> None:
    with _bulk_lock:
        _bulk_previews.clear()


async def require_human_admin_operator(
    authorization: Optional[str] = Header(None),
    x_omnis_api_key: Optional[str] = Header(None, alias="X-OMNIS-API-KEY"),
    x_sync_api_key: Optional[str] = Header(None, alias="X-Sync-Api-Key"),
    db: AsyncSession = Depends(get_db),
) -> User:
    """
    Striktní dependency pro `/api/admin/iam/*`:
    - Odmítá M2M `api_key` / `bearer_api_key` (`service-sync-client`) kódem HTTP 403.
    - Vyžaduje platný lidský JWT, `ADMIN_OPERATOR`, `account_status == ACTIVE`,
      shodu `token_version`, `jti_hash` a nezrušenou `user_sessions` řádku (pokud je v JWT `sid`).
    """
    _ensure_sql_db(db)
    service_keys = _candidate_service_keys()

    if _matches_service_key(x_omnis_api_key, service_keys) or _matches_service_key(x_sync_api_key, service_keys):
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="M2M_API_KEY_FORBIDDEN: IAM mutace vyžadují ověřený lidský JWT účtu ADMIN_OPERATOR.",
        )

    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Chybějící Bearer JWT token.",
        )

    raw_token = authorization[7:].strip()
    if _matches_service_key(raw_token, service_keys):
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="M2M_API_KEY_FORBIDDEN: IAM mutace vyžadují ověřený lidský JWT účtu ADMIN_OPERATOR.",
        )

    payload = decode_access_token(raw_token)
    if not payload or not payload.get("sub"):
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Neplatný JWT token.")

    username = str(payload["sub"])
    res = await db.execute(select(User).where(User.username == username))
    actor = res.scalar_one_or_none()
    if actor is None:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Účet operátora neexistuje.")

    actor_tv = int(getattr(actor, "token_version", 1) or 1)
    jwt_tv = payload.get("tv")
    if jwt_tv is None:
        if actor_tv > 1:
            raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Token byl zneplatněn (chybí token_version).")
    else:
        try:
            parsed_tv = int(jwt_tv)
        except (TypeError, ValueError) as exc:
            raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Neplatný claim token_version.") from exc
        if parsed_tv != actor_tv:
            raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Token byl zneplatněn (token_version mismatch).")

    sid = payload.get("sid")
    if sid:
        sess_res = await db.execute(
            select(UserSession).where(UserSession.id == str(sid), UserSession.user_id == str(actor.id))
        )
        sess = sess_res.scalar_one_or_none()
        now_utc = _now_utc()
        if (
            sess is None
            or sess.revoked_at is not None
            or (_as_utc(sess.expires_at) is not None and _as_utc(sess.expires_at) <= now_utc)
        ):
            raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Relace byla ukončena nebo expirovala.")
        raw_jti = payload.get("jti")
        if raw_jti and not hmac.compare_digest(_hash_token(str(raw_jti)), str(sess.jti_hash)):
            raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Token jti neodpovídá aktivní relaci.")

    actor_status = _normalize_status(actor)
    if not actor.is_active or not actor.is_approved or actor_status != AccountStatus.ACTIVE:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Účet operátora není aktivní a schválený.",
        )
    if str(actor.role or "").upper() != UserRole.ADMIN_OPERATOR.value:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Vyžadována role ADMIN_OPERATOR.",
        )

    await set_pg_rls_context(db, str(actor.id), actor.role)
    return actor


def create_step_up_token(user: User, ttl_minutes: int = 5) -> str:
    """Vydá krátkodobý step-up token pro kritické IAM operace."""
    now = _now_utc()
    return jwt.encode(
        {
            "sub": user.username,
            "uid": str(user.id),
            "tv": int(getattr(user, "token_version", 1) or 1),
            "token_type": "step_up",
            "iss": JWT_ISSUER,
            "iat": now,
            "exp": now + timedelta(minutes=max(1, min(15, ttl_minutes))),
            "jti": uuid.uuid4().hex,
        },
        SECRET_KEY,
        algorithm=ALGORITHM,
    )


def verify_step_up_reauth(
    actor: User,
    step_up_password: Optional[str],
    step_up_reauth_token: Optional[str],
) -> None:
    """Ověří heslo operátora nebo krátkodobý step-up token (fail-closed HTTP 401/403)."""
    if step_up_password:
        if not actor.hashed_password or not verify_password(step_up_password, actor.hashed_password):
            raise HTTPException(
                status_code=status.HTTP_401_UNAUTHORIZED,
                detail="Step-up ověření heslem selhalo.",
            )
        return

    if step_up_reauth_token:
        try:
            payload = jwt.decode(
                step_up_reauth_token,
                SECRET_KEY,
                algorithms=[ALGORITHM],
                issuer=JWT_ISSUER,
            )
        except Exception as exc:
            raise HTTPException(
                status_code=status.HTTP_401_UNAUTHORIZED,
                detail="Neplatný nebo expirovaný step-up token.",
            ) from exc

        if (
            payload.get("token_type") != "step_up"
            or str(payload.get("sub")) != str(actor.username)
            or int(payload.get("tv", -1)) != int(getattr(actor, "token_version", 1) or 1)
        ):
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail="Step-up token nepatří aktivnímu operátorovi nebo byl zneplatněn.",
            )
        return

    raise HTTPException(
        status_code=status.HTTP_403_FORBIDDEN,
        detail="STEP_UP_REQUIRED: Kritická IAM operace vyžaduje step_up_password nebo step_up_reauth_token.",
    )


async def append_iam_audit_event(
    db: AsyncSession,
    *,
    actor: User,
    target_user_id: str,
    action: str,
    reason: str,
    diff_summary: Dict[str, Any],
    tier: str = "APPROVED",
    override_active: bool = False,
) -> str:
    """
    Transakčně přidá PII-redigovaný záznam do `public.zk_audit_ledger` bez předčasného commitu.
    Na PostgreSQL 17 nechá trigger `trg_zk_audit_ledger_before_insert` spočítat kanonický hash;
    na SQLite spočítá stejný hash dle `ZkAuditLedgerService`. Současně v payloadu uchová i
    `OMNIS-AUDIT-CHAIN||...` otisk z `backend/schemas/akge.py`.
    """
    safe_reason = redact_sensitive_text(reason)[:500]
    safe_diff = _redact_mapping(diff_summary)
    nonce = uuid.uuid4().hex[:16]
    entry_uuid = str(uuid.uuid4())
    event_query_payload = json.dumps(
        {
            "action": action,
            "actor_id": str(actor.id),
            "target_user_id": str(target_user_id),
            "diff_summary": safe_diff,
        },
        sort_keys=True,
        ensure_ascii=False,
    )
    query_hash = ZkAuditLedgerService.hash_query(event_query_payload)
    r_systemic = 0.90 if not override_active else 0.75
    clean_tier = (tier or "APPROVED").strip().upper()[:32]
    dialect = _dialect_name(db)

    if dialect == "postgresql":
        await db.execute(text("SET LOCAL lock_timeout = '1500ms'"))
        await db.execute(text("SET LOCAL statement_timeout = '4s'"))
        prev_res = await db.execute(
            text("SELECT commitment_hash FROM public.zk_audit_ledger ORDER BY seq_id DESC LIMIT 1 FOR UPDATE")
        )
        prev_hash = prev_res.scalar_one_or_none() or "GENESIS"
    else:
        await ZkAuditLedgerService.ensure_sqlite_immutability_triggers(db)
        prev_res = await db.execute(
            select(ZkAuditLedgerEntry.commitment_hash).order_by(ZkAuditLedgerEntry.seq_id.desc()).limit(1)
        )
        prev_hash = prev_res.scalar_one_or_none() or "GENESIS"

    akge_commit = CryptographicAuditCommitment.generate(
        query=event_query_payload,
        r_systemic=r_systemic,
        tier=clean_tier,
        nonce=nonce,
        override_active=override_active,
        prev_commitment_hash=prev_hash,
    )
    ledger_payload = {
        "event_type": "USER_IAM_ACTION",
        "action": action,
        "actor_id": str(actor.id),
        "target_user_id": str(target_user_id),
        "reason": safe_reason,
        "diff_summary": safe_diff,
        "akge_chain_format": akge_commit.algorithm,
        "akge_commitment_hash": akge_commit.commitment_hash,
        "recorded_at_utc": _now_utc().isoformat(),
    }

    if dialect == "postgresql":
        insert_res = await db.execute(
            text(
                """
                INSERT INTO public.zk_audit_ledger
                    (entry_id, user_id, query_hash, r_systemic, tier, nonce, override_active, payload_json)
                VALUES
                    (CAST(:entry_id AS uuid), :user_id, :query_hash, :r_systemic, :tier, :nonce, :override_active, CAST(:payload_json AS jsonb))
                RETURNING commitment_hash
                """
            ),
            {
                "entry_id": entry_uuid,
                "user_id": str(target_user_id),
                "query_hash": query_hash,
                "r_systemic": r_systemic,
                "tier": clean_tier,
                "nonce": nonce,
                "override_active": bool(override_active),
                "payload_json": json.dumps(ledger_payload, ensure_ascii=False),
            },
        )
        return str(insert_res.scalar_one())

    canonical_hash = ZkAuditLedgerService.compute_canonical_commitment(
        prev_hash=prev_hash,
        query_hash=query_hash,
        r_systemic=r_systemic,
        tier=clean_tier,
        nonce=nonce,
        override_active=bool(override_active),
    )
    entry = ZkAuditLedgerEntry(
        entry_id=entry_uuid,
        user_id=str(target_user_id),
        query_hash=query_hash,
        r_systemic=r_systemic,
        tier=clean_tier,
        nonce=nonce,
        override_active=bool(override_active),
        prev_hash=prev_hash,
        commitment_hash=canonical_hash,
        payload_json=ledger_payload,
    )
    db.add(entry)
    await db.flush()
    return canonical_hash


async def _get_target_user_or_404(db: AsyncSession, user_id: str, *, for_update: bool = False) -> User:
    stmt = select(User).where(User.id == user_id)
    if for_update and _dialect_name(db) == "postgresql":
        stmt = stmt.with_for_update()
    res = await db.execute(stmt)
    target = res.scalar_one_or_none()
    if target is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Uživatel nebyl nalezen.")
    return target


async def _lock_and_check_last_admin(db: AsyncSession, target_user: User) -> None:
    """
    Ochrana posledního aktivního a schváleného `ADMIN_OPERATOR` účtu na úrovni transakce.
    """
    target_is_active_admin = (
        str(target_user.role or "").upper() == UserRole.ADMIN_OPERATOR.value
        and bool(target_user.is_active)
        and bool(target_user.is_approved)
        and _normalize_status(target_user) == AccountStatus.ACTIVE
    )
    if not target_is_active_admin:
        return

    stmt = select(User.id).where(
        User.role == UserRole.ADMIN_OPERATOR.value,
        User.is_active.is_(True),
        User.is_approved.is_(True),
        User.account_status == AccountStatus.ACTIVE.value,
    )
    if _dialect_name(db) == "postgresql":
        stmt = stmt.with_for_update()
    res = await db.execute(stmt)
    active_admin_ids = [str(row[0]) for row in res.fetchall()]
    remaining = [aid for aid in active_admin_ids if aid != str(target_user.id)]
    if not remaining:
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail="LAST_ACTIVE_ADMIN_PROTECTED: Nelze suspendovat, degradovat ani anonymizovat posledního aktivního administrátora.",
        )


async def _revoke_all_user_sessions(
    db: AsyncSession,
    *,
    user_id: str,
    revoked_by: str,
    reason: str,
) -> int:
    now_utc = _now_utc()
    active_res = await db.execute(
        select(UserSession).where(
            UserSession.user_id == user_id,
            UserSession.revoked_at.is_(None),
        )
    )
    active_sessions = active_res.scalars().all()
    safe_reason = redact_sensitive_text(reason)[:255]
    for sess in active_sessions:
        sess.revoked_at = now_utc
        sess.revoked_by = revoked_by
        sess.revoked_reason = safe_reason
    return len(active_sessions)


async def _build_quota_status(db: AsyncSession, user: User) -> UserQuotaStatusResponse:
    today_utc = _now_utc().date()
    role_key = _normalize_role(user.role).value
    default_rpm = DEFAULT_ROLE_RPM_LIMITS.get(role_key, 20)
    default_daily = DEFAULT_ROLE_DAILY_TOKEN_BUDGETS.get(role_key, 200_000)

    policy = (
        await db.execute(select(UserQuotaPolicy).where(UserQuotaPolicy.user_id == str(user.id)))
    ).scalar_one_or_none()
    usage = (
        await db.execute(
            select(UserQuotaUsageDaily).where(
                UserQuotaUsageDaily.user_id == str(user.id),
                UserQuotaUsageDaily.usage_date_utc == today_utc,
            )
        )
    ).scalar_one_or_none()

    now_utc = _now_utc()
    policy_active = policy is not None and (
        policy.boost_expires_at is None or (_as_utc(policy.boost_expires_at) or now_utc) > now_utc
    )
    eff_rpm = (
        int(policy.rpm_limit)
        if (policy_active and policy is not None and policy.rpm_limit is not None)
        else default_rpm
    )
    eff_daily = (
        int(policy.daily_token_budget)
        if (policy_active and policy is not None and policy.daily_token_budget is not None)
        else default_daily
    )

    total_tokens = int(usage.total_tokens_used) if usage else 0
    if eff_daily <= 0:
        usage_pct = 100.0 if total_tokens > 0 else 0.0
    else:
        usage_pct = round(min(100.0, (total_tokens / eff_daily) * 100.0), 2)

    return UserQuotaStatusResponse(
        user_id=str(user.id),
        usage_date_utc=today_utc,
        role_default_rpm_limit=default_rpm,
        role_default_daily_token_budget=default_daily,
        override_rpm_limit=policy.rpm_limit if policy else None,
        override_daily_token_budget=policy.daily_token_budget if policy else None,
        effective_rpm_limit=eff_rpm,
        effective_daily_token_budget=eff_daily,
        max_payload_bytes=policy.max_payload_bytes if policy else None,
        allowed_models=list(policy.allowed_models_json) if (policy and policy.allowed_models_json is not None) else None,
        boost_expires_at=_as_utc(policy.boost_expires_at) if policy else None,
        reason=redact_sensitive_text(policy.reason) if policy else None,
        requests_count=int(usage.requests_count) if usage else 0,
        prompt_tokens_used=int(usage.prompt_tokens_used) if usage else 0,
        completion_tokens_used=int(usage.completion_tokens_used) if usage else 0,
        total_tokens_used=total_tokens,
        blocked_429_count=int(usage.blocked_429_count) if usage else 0,
        usage_pct=usage_pct,
        updated_at=_as_utc(usage.updated_at) if usage else (_as_utc(policy.updated_at) if policy else None),
    )


def _session_to_response(sess: UserSession) -> UserSessionResponse:
    now_utc = _now_utc()
    exp = _as_utc(sess.expires_at) or now_utc
    is_active = sess.revoked_at is None and exp > now_utc
    return UserSessionResponse(
        id=str(sess.id),
        user_id=str(sess.user_id),
        device_label=sess.device_label,
        platform=sess.platform,
        app_version_code=sess.app_version_code,
        ip_masked=sess.ip_masked,
        user_agent_short=sess.user_agent_short,
        created_at=_as_utc(sess.created_at) or now_utc,
        last_seen_at=_as_utc(sess.last_seen_at) or now_utc,
        expires_at=exp,
        revoked_at=_as_utc(sess.revoked_at),
        revoked_by=sess.revoked_by,
        revoked_reason=sess.revoked_reason,
        is_active=is_active,
    )


def _user_to_summary(user: User, active_sessions_count: int, quota_usage_pct: float) -> AdminUserSummary:
    return AdminUserSummary(
        id=str(user.id),
        username=user.username,
        email_masked=mask_email(user.email),
        role=_normalize_role(user.role),
        account_status=_normalize_status(user),
        is_active=bool(user.is_active),
        is_approved=bool(user.is_approved),
        auth_provider=_auth_provider_for(user),  # type: ignore[arg-type]
        token_version=int(getattr(user, "token_version", 1) or 1),
        failed_login_count=int(getattr(user, "failed_login_count", 0) or 0),
        locked_until=_as_utc(getattr(user, "locked_until", None)),
        last_login_at=_as_utc(getattr(user, "last_login_at", None)),
        capability_scopes=_sanitize_scopes(getattr(user, "capability_scopes", None)),
        active_sessions_count=active_sessions_count,
        quota_usage_pct=quota_usage_pct,
        created_at=_as_utc(user.created_at),
        updated_at=_as_utc(getattr(user, "updated_at", None)),
    )


def _approval_to_response(req: IamApprovalRequest) -> ApprovalRequestResponse:
    return ApprovalRequestResponse(
        id=str(req.id),
        target_user_id=str(req.target_user_id),
        requested_by=str(req.requested_by),
        approved_by=str(req.approved_by) if req.approved_by else None,
        action_type=ApprovalActionType(req.action_type),
        payload_json=_redact_mapping(dict(req.payload_json or {})),
        status=ApprovalStatus(req.status),
        reason=redact_sensitive_text(req.reason),
        ticket_ref=req.ticket_ref,
        expires_at=_as_utc(req.expires_at) or _now_utc(),
        created_at=_as_utc(req.created_at) or _now_utc(),
        resolved_at=_as_utc(req.resolved_at),
    )


# ==============================================================================
# 1. GET /users — stránkovaný adresář uživatelů
# ==============================================================================

@router.get("/users", response_model=AdminUserPageResponse)
async def list_users_directory(
    status_filter: Optional[AccountStatus] = Query(default=None, alias="status"),
    role: Optional[UserRole] = Query(default=None),
    search: Optional[str] = Query(default=None, max_length=120),
    app_version_lt: Optional[int] = Query(default=None, ge=1, le=1_000_000),
    quota_usage_gte_pct: Optional[float] = Query(default=None, ge=0.0, le=100.0),
    auth_provider: Optional[str] = Query(default="all", pattern="^(all|local|google)$"),
    page: int = Query(default=1, ge=1, le=10_000),
    page_size: int = Query(default=25, ge=1, le=200),
    _actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    stmt = select(User)
    if status_filter is not None:
        stmt = stmt.where(User.account_status == status_filter.value)
    if role is not None:
        stmt = stmt.where(User.role == role.value)
    if search and search.strip():
        escaped = search.strip().lower().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        pattern = f"%{escaped}%"
        stmt = stmt.where(
            or_(
                func.lower(User.username).like(pattern, escape="\\"),
                func.lower(User.email).like(pattern, escape="\\"),
                User.id == search.strip(),
            )
        )
    if auth_provider == "google":
        stmt = stmt.where(User.google_id.is_not(None))
    elif auth_provider == "local":
        stmt = stmt.where(User.google_id.is_(None))
    if app_version_lt is not None:
        version_subq = (
            select(UserSession.user_id)
            .where(
                UserSession.revoked_at.is_(None),
                UserSession.app_version_code.is_not(None),
                UserSession.app_version_code < app_version_lt,
            )
            .distinct()
        )
        stmt = stmt.where(User.id.in_(version_subq))

    res = await db.execute(stmt.order_by(User.created_at.desc()))
    all_users = list(res.scalars().all())
    now_utc = _now_utc()

    enriched: List[AdminUserSummary] = []
    for u in all_users:
        sess_count_res = await db.execute(
            select(func.count(UserSession.id)).where(
                UserSession.user_id == str(u.id),
                UserSession.revoked_at.is_(None),
                UserSession.expires_at > now_utc,
            )
        )
        active_sess = int(sess_count_res.scalar_one() or 0)
        q_status = await _build_quota_status(db, u)
        if quota_usage_gte_pct is not None and q_status.usage_pct < quota_usage_gte_pct:
            continue
        enriched.append(_user_to_summary(u, active_sess, q_status.usage_pct))

    total = len(enriched)
    start = (page - 1) * page_size
    end = start + page_size
    page_items = enriched[start:end]
    return AdminUserPageResponse(
        items=page_items,
        total=total,
        page=page,
        page_size=page_size,
        has_next=end < total,
    )


# ==============================================================================
# 2. GET /users/{user_id} — detail účtu
# ==============================================================================

@router.get("/users/{user_id}", response_model=AdminUserDetailResponse)
async def get_user_detail(
    user_id: str,
    _actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    target = await _get_target_user_or_404(db, user_id)
    now_utc = _now_utc()

    profile = (
        await db.execute(select(UserProfile).where(UserProfile.user_id == str(target.id)))
    ).scalar_one_or_none()
    pref_keys = sorted(list((profile.preferences_json or {}).keys())) if (profile and isinstance(profile.preferences_json, dict)) else []

    sessions_rows = (
        await db.execute(
            select(UserSession)
            .where(UserSession.user_id == str(target.id))
            .order_by(UserSession.created_at.desc())
            .limit(50)
        )
    ).scalars().all()
    sessions = [_session_to_response(s) for s in sessions_rows]
    active_sessions_count = sum(1 for s in sessions if s.is_active)

    quota = await _build_quota_status(db, target)

    note_rows = (
        await db.execute(
            select(UserSecurityNote)
            .where(UserSecurityNote.user_id == str(target.id))
            .order_by(UserSecurityNote.created_at.desc())
            .limit(50)
        )
    ).scalars().all()
    notes = [
        SecurityNoteResponse(
            id=str(n.id),
            user_id=str(n.user_id),
            author_id=str(n.author_id),
            tag=SecurityNoteTag(n.tag) if n.tag else None,
            note_text=redact_sensitive_text(n.note_text),
            created_at=_as_utc(n.created_at) or now_utc,
        )
        for n in note_rows
    ]

    audit_rows = (
        await db.execute(
            select(ZkAuditLedgerEntry)
            .where(ZkAuditLedgerEntry.user_id == str(target.id))
            .order_by(ZkAuditLedgerEntry.seq_id.desc())
            .limit(20)
        )
    ).scalars().all()
    recent_audit = [
        AuditSnippetResponse(
            seq_id=int(a.seq_id),
            entry_id=str(a.entry_id),
            tier=str(a.tier),
            override_active=bool(a.override_active),
            commitment_hash=str(a.commitment_hash),
            payload_summary=_redact_mapping(dict(a.payload_json or {})),
            created_at=_as_utc(a.created_at) or now_utc,
        )
        for a in audit_rows
    ]

    return AdminUserDetailResponse(
        summary=_user_to_summary(target, active_sessions_count, quota.usage_pct),
        status_reason=redact_sensitive_text(getattr(target, "status_reason", None)) or None,
        anonymized_at=_as_utc(getattr(target, "anonymized_at", None)),
        profile_preferences_keys=pref_keys,
        quota=quota,
        sessions=sessions,
        notes=notes,
        recent_audit_events=recent_audit,
    )


# ==============================================================================
# 3. PATCH /users/{user_id}/status — řízený přechod životního cyklu
# ==============================================================================

@router.patch("/users/{user_id}/status", response_model=IamActionResultResponse)
async def update_user_status(
    user_id: str,
    body: UserStatusUpdateRequest,
    actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    target = await _get_target_user_or_404(db, user_id, for_update=True)
    current_status = _normalize_status(target)
    desired_status = body.target_status

    if str(actor.id) == str(target.id) and desired_status != AccountStatus.ACTIVE:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="ANTI_SELF_LOCKOUT: Administrátor nemůže suspendovat nebo uzamknout vlastní účet.",
        )

    if desired_status not in ALLOWED_STATUS_TRANSITIONS[current_status]:
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail=f"Nepovolený přechod stavu účtu: {current_status.value} -> {desired_status.value}.",
        )

    if desired_status == AccountStatus.DELETED_TOMBSTONE:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Pro DELETED_TOMBSTONE použijte dedikovaný endpoint POST /users/{user_id}/gdpr-erase.",
        )

    target_is_admin = _normalize_role(target.role) == UserRole.ADMIN_OPERATOR

    # Four-eyes workflow pro reaktivaci/odemčení účtu ADMIN_OPERATOR
    if target_is_admin and current_status in (AccountStatus.SUSPENDED, AccountStatus.LOCKED_SECURITY) and desired_status == AccountStatus.ACTIVE:
        action_type = (
            ApprovalActionType.UNLOCK_ADMIN_SECURITY
            if current_status == AccountStatus.LOCKED_SECURITY
            else ApprovalActionType.REACTIVATE_ADMIN
        )
        approval = IamApprovalRequest(
            id=str(uuid.uuid4()),
            target_user_id=str(target.id),
            requested_by=str(actor.id),
            action_type=action_type.value,
            payload_json={
                "from_status": current_status.value,
                "to_status": desired_status.value,
            },
            status=ApprovalStatus.PENDING.value,
            reason=redact_sensitive_text(body.reason),
            ticket_ref=body.ticket_ref,
            expires_at=_now_utc() + timedelta(hours=24),
        )
        db.add(approval)
        commit_hash = await append_iam_audit_event(
            db,
            actor=actor,
            target_user_id=str(target.id),
            action="REQUEST_ADMIN_STATUS_CHANGE",
            reason=body.reason,
            diff_summary={"from_status": current_status.value, "requested_status": desired_status.value},
            tier="ESCALATED",
        )
        await db.commit()
        return IamActionResultResponse(
            status="approval_required",
            action="UPDATE_STATUS",
            target_user_id=str(target.id),
            approval_required=True,
            approval_request_id=str(approval.id),
            token_version=int(target.token_version or 1),
            audit_commitment_hash=commit_hash,
            details={"from_status": current_status.value, "requested_status": desired_status.value},
        )

    revoked_count = 0
    if desired_status in (AccountStatus.SUSPENDED, AccountStatus.LOCKED_SECURITY, AccountStatus.OFFBOARDING):
        await _lock_and_check_last_admin(db, target)
        target.is_active = False
        target.token_version = int(target.token_version or 1) + 1
        revoked_count = await _revoke_all_user_sessions(
            db,
            user_id=str(target.id),
            revoked_by=str(actor.id),
            reason=f"STATUS_{desired_status.value}: {body.reason}",
        )
    elif desired_status == AccountStatus.ACTIVE:
        target.is_active = True
        target.is_approved = True
        target.failed_login_count = 0
        target.locked_until = None

    target.account_status = desired_status.value
    target.status_reason = redact_sensitive_text(body.reason)[:500]
    target.updated_at = _now_utc()

    commit_hash = await append_iam_audit_event(
        db,
        actor=actor,
        target_user_id=str(target.id),
        action="UPDATE_ACCOUNT_STATUS",
        reason=body.reason,
        diff_summary={
            "from_status": current_status.value,
            "to_status": desired_status.value,
            "revoked_sessions": revoked_count,
            "token_version": int(target.token_version or 1),
        },
        tier="RESTRICTED" if desired_status == AccountStatus.LOCKED_SECURITY else "APPROVED",
    )
    await db.commit()
    return IamActionResultResponse(
        status="success",
        action="UPDATE_STATUS",
        target_user_id=str(target.id),
        token_version=int(target.token_version or 1),
        revoked_sessions_count=revoked_count,
        audit_commitment_hash=commit_hash,
        details={"from_status": current_status.value, "to_status": desired_status.value},
    )


# ==============================================================================
# 4. PATCH /users/{user_id}/role — změna role (four-eyes pro povýšení na ADMIN)
# ==============================================================================

@router.patch("/users/{user_id}/role", response_model=IamActionResultResponse)
async def update_user_role(
    user_id: str,
    body: UserRoleUpdateRequest,
    actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    verify_step_up_reauth(actor, body.step_up_password, body.step_up_reauth_token)
    target = await _get_target_user_or_404(db, user_id, for_update=True)
    _ensure_not_tombstoned(target)
    old_role = _normalize_role(target.role)
    new_role = body.new_role

    if str(actor.id) == str(target.id) and new_role != UserRole.ADMIN_OPERATOR:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="ANTI_SELF_LOCKOUT: Administrátor si nemůže sám odebrat roli ADMIN_OPERATOR.",
        )
    if old_role == new_role:
        return IamActionResultResponse(
            status="no_change",
            action="UPDATE_ROLE",
            target_user_id=str(target.id),
            token_version=int(target.token_version or 1),
            details={"role": old_role.value},
        )

    # Povýšení na ADMIN_OPERATOR vyžaduje four-eyes schválení druhým administrátorem
    if new_role == UserRole.ADMIN_OPERATOR:
        approval = IamApprovalRequest(
            id=str(uuid.uuid4()),
            target_user_id=str(target.id),
            requested_by=str(actor.id),
            action_type=ApprovalActionType.PROMOTE_TO_ADMIN.value,
            payload_json={"old_role": old_role.value, "new_role": new_role.value},
            status=ApprovalStatus.PENDING.value,
            reason=redact_sensitive_text(body.reason),
            ticket_ref=body.ticket_ref,
            expires_at=_now_utc() + timedelta(hours=24),
        )
        db.add(approval)
        commit_hash = await append_iam_audit_event(
            db,
            actor=actor,
            target_user_id=str(target.id),
            action="REQUEST_PROMOTE_TO_ADMIN",
            reason=body.reason,
            diff_summary={"old_role": old_role.value, "requested_role": new_role.value},
            tier="ESCALATED",
        )
        await db.commit()
        return IamActionResultResponse(
            status="approval_required",
            action="UPDATE_ROLE",
            target_user_id=str(target.id),
            approval_required=True,
            approval_request_id=str(approval.id),
            token_version=int(target.token_version or 1),
            audit_commitment_hash=commit_hash,
            details={"old_role": old_role.value, "requested_role": new_role.value},
        )

    if old_role == UserRole.ADMIN_OPERATOR:
        await _lock_and_check_last_admin(db, target)

    target.role = new_role.value
    target.token_version = int(target.token_version or 1) + 1
    target.updated_at = _now_utc()
    revoked_count = await _revoke_all_user_sessions(
        db,
        user_id=str(target.id),
        revoked_by=str(actor.id),
        reason=f"ROLE_CHANGE_{old_role.value}_TO_{new_role.value}",
    )
    commit_hash = await append_iam_audit_event(
        db,
        actor=actor,
        target_user_id=str(target.id),
        action="UPDATE_USER_ROLE",
        reason=body.reason,
        diff_summary={
            "old_role": old_role.value,
            "new_role": new_role.value,
            "revoked_sessions": revoked_count,
            "token_version": int(target.token_version),
        },
        tier="RESTRICTED" if old_role == UserRole.ADMIN_OPERATOR else "APPROVED",
    )
    await db.commit()
    return IamActionResultResponse(
        status="success",
        action="UPDATE_ROLE",
        target_user_id=str(target.id),
        token_version=int(target.token_version),
        revoked_sessions_count=revoked_count,
        audit_commitment_hash=commit_hash,
        details={"old_role": old_role.value, "new_role": new_role.value},
    )


# ==============================================================================
# 5. PUT /users/{user_id}/scopes — jemná capability scopes oprávnění
# ==============================================================================

@router.put("/users/{user_id}/scopes", response_model=IamActionResultResponse)
async def update_user_scopes(
    user_id: str,
    body: UserScopesUpdateRequest,
    actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    target = await _get_target_user_or_404(db, user_id, for_update=True)
    _ensure_not_tombstoned(target)
    old_scopes = [s.value for s in _sanitize_scopes(getattr(target, "capability_scopes", None))]
    new_scopes = [s.value for s in body.capability_scopes]
    target.capability_scopes = new_scopes
    target.updated_at = _now_utc()

    commit_hash = await append_iam_audit_event(
        db,
        actor=actor,
        target_user_id=str(target.id),
        action="UPDATE_CAPABILITY_SCOPES",
        reason=body.reason,
        diff_summary={"old_scopes": old_scopes, "new_scopes": new_scopes},
    )
    await db.commit()
    return IamActionResultResponse(
        status="success",
        action="UPDATE_SCOPES",
        target_user_id=str(target.id),
        token_version=int(target.token_version or 1),
        audit_commitment_hash=commit_hash,
        details={"capability_scopes": new_scopes},
    )


# ==============================================================================
# 6. GET/PUT /users/{user_id}/quota & POST /users/{user_id}/quota/reset-daily
# ==============================================================================

@router.get("/users/{user_id}/quota", response_model=UserQuotaStatusResponse)
async def get_user_quota(
    user_id: str,
    _actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    target = await _get_target_user_or_404(db, user_id)
    return await _build_quota_status(db, target)


@router.put("/users/{user_id}/quota", response_model=UserQuotaStatusResponse)
async def update_user_quota(
    user_id: str,
    body: UserQuotaUpdateRequest,
    actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    target = await _get_target_user_or_404(db, user_id)
    _ensure_not_tombstoned(target)
    role_key = _normalize_role(target.role).value
    default_rpm = DEFAULT_ROLE_RPM_LIMITS.get(role_key, 20)
    default_daily = DEFAULT_ROLE_DAILY_TOKEN_BUDGETS.get(role_key, 200_000)

    if body.rpm_limit == 0 or body.daily_token_budget == 0:
        verify_step_up_reauth(actor, body.step_up_password, body.step_up_reauth_token)

    exceeds_default = (
        (body.rpm_limit is not None and body.rpm_limit > default_rpm)
        or (body.daily_token_budget is not None and body.daily_token_budget > default_daily)
    )
    if exceeds_default and body.boost_expires_at is None:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_ENTITY,
            detail="Navýšení kvóty nad výchozí strop role vyžaduje budoucí UTC boost_expires_at.",
        )

    policy = (
        await db.execute(select(UserQuotaPolicy).where(UserQuotaPolicy.user_id == str(target.id)))
    ).scalar_one_or_none()
    now_utc = _now_utc()
    if policy is None:
        policy = UserQuotaPolicy(
            user_id=str(target.id),
            rpm_limit=body.rpm_limit,
            daily_token_budget=body.daily_token_budget,
            max_payload_bytes=body.max_payload_bytes,
            allowed_models_json=body.allowed_models,
            boost_expires_at=body.boost_expires_at,
            reason=redact_sensitive_text(body.reason)[:500],
            updated_by=str(actor.id),
            updated_at=now_utc,
        )
        db.add(policy)
    else:
        policy.rpm_limit = body.rpm_limit
        policy.daily_token_budget = body.daily_token_budget
        policy.max_payload_bytes = body.max_payload_bytes
        policy.allowed_models_json = body.allowed_models
        policy.boost_expires_at = body.boost_expires_at
        policy.reason = redact_sensitive_text(body.reason)[:500]
        policy.updated_by = str(actor.id)
        policy.updated_at = now_utc

    await append_iam_audit_event(
        db,
        actor=actor,
        target_user_id=str(target.id),
        action="UPDATE_QUOTA_POLICY",
        reason=body.reason,
        diff_summary={
            "rpm_limit": body.rpm_limit,
            "daily_token_budget": body.daily_token_budget,
            "max_payload_bytes": body.max_payload_bytes,
            "boost_expires_at": body.boost_expires_at.isoformat() if body.boost_expires_at else None,
        },
        tier="RESTRICTED" if (body.rpm_limit == 0 or body.daily_token_budget == 0) else "APPROVED",
    )
    await db.commit()
    return await _build_quota_status(db, target)


@router.post("/users/{user_id}/quota/reset-daily", response_model=IamActionResultResponse)
async def reset_user_daily_quota(
    user_id: str,
    body: QuotaResetDailyRequest,
    actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    target = await _get_target_user_or_404(db, user_id)
    _ensure_not_tombstoned(target)
    today_utc = _now_utc().date()
    usage = (
        await db.execute(
            select(UserQuotaUsageDaily).where(
                UserQuotaUsageDaily.user_id == str(target.id),
                UserQuotaUsageDaily.usage_date_utc == today_utc,
            )
        )
    ).scalar_one_or_none()
    prev_tokens = int(usage.total_tokens_used) if usage else 0
    if usage is not None:
        usage.requests_count = 0
        usage.prompt_tokens_used = 0
        usage.completion_tokens_used = 0
        usage.total_tokens_used = 0
        usage.blocked_429_count = 0
        usage.updated_at = _now_utc()

    commit_hash = await append_iam_audit_event(
        db,
        actor=actor,
        target_user_id=str(target.id),
        action="RESET_DAILY_QUOTA",
        reason=body.reason,
        diff_summary={"usage_date_utc": today_utc.isoformat(), "previous_total_tokens": prev_tokens},
    )
    await db.commit()
    return IamActionResultResponse(
        status="success",
        action="RESET_DAILY_QUOTA",
        target_user_id=str(target.id),
        audit_commitment_hash=commit_hash,
        details={"usage_date_utc": today_utc.isoformat(), "previous_total_tokens": prev_tokens},
    )


# ==============================================================================
# 7. GET /users/{user_id}/sessions
# ==============================================================================

@router.get("/users/{user_id}/sessions", response_model=List[UserSessionResponse])
async def list_user_sessions(
    user_id: str,
    _actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    await _get_target_user_or_404(db, user_id)
    rows = (
        await db.execute(
            select(UserSession)
            .where(UserSession.user_id == user_id)
            .order_by(UserSession.created_at.desc())
            .limit(100)
        )
    ).scalars().all()
    return [_session_to_response(s) for s in rows]


# ==============================================================================
# 8. DELETE /users/{user_id}/sessions/{session_id}
# ==============================================================================

@router.delete("/users/{user_id}/sessions/{session_id}", response_model=IamActionResultResponse)
async def revoke_single_session(
    user_id: str,
    session_id: str,
    reason: str = Query(default="Remote admin session revocation", min_length=8, max_length=500),
    body: Optional[SessionRevokeRequest] = Body(default=None),
    actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    await _get_target_user_or_404(db, user_id)
    effective_reason = body.reason if body is not None else reason
    sess = (
        await db.execute(
            select(UserSession).where(UserSession.id == session_id, UserSession.user_id == user_id)
        )
    ).scalar_one_or_none()
    if sess is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Relace nebyla nalezena.")

    already_revoked = sess.revoked_at is not None
    if not already_revoked:
        sess.revoked_at = _now_utc()
        sess.revoked_by = str(actor.id)
        sess.revoked_reason = redact_sensitive_text(effective_reason)[:255]

    commit_hash = await append_iam_audit_event(
        db,
        actor=actor,
        target_user_id=user_id,
        action="REVOKE_SESSION",
        reason=effective_reason,
        diff_summary={"session_id": session_id, "already_revoked": already_revoked},
    )
    await db.commit()
    return IamActionResultResponse(
        status="success",
        action="REVOKE_SESSION",
        target_user_id=user_id,
        revoked_sessions_count=0 if already_revoked else 1,
        audit_commitment_hash=commit_hash,
        details={"session_id": session_id, "already_revoked": already_revoked},
    )


# ==============================================================================
# 9. POST /users/{user_id}/sessions/kill-all
# ==============================================================================

@router.post("/users/{user_id}/sessions/kill-all", response_model=IamActionResultResponse)
async def kill_all_user_sessions(
    user_id: str,
    body: KillAllSessionsRequest,
    actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    target = await _get_target_user_or_404(db, user_id, for_update=True)
    _ensure_not_tombstoned(target)
    target_is_admin = _normalize_role(target.role) == UserRole.ADMIN_OPERATOR
    if target_is_admin or body.zero_daily_quota:
        verify_step_up_reauth(actor, body.step_up_password, body.step_up_reauth_token)
    if str(actor.id) == str(target.id):
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="ANTI_SELF_LOCKOUT: Použijte standardní odhlášení místo kill-all nad vlastním účtem.",
        )

    target.token_version = int(target.token_version or 1) + 1
    target.updated_at = _now_utc()
    revoked_count = await _revoke_all_user_sessions(
        db,
        user_id=str(target.id),
        revoked_by=str(actor.id),
        reason=body.reason,
    )

    if body.zero_daily_quota:
        policy = (
            await db.execute(select(UserQuotaPolicy).where(UserQuotaPolicy.user_id == str(target.id)))
        ).scalar_one_or_none()
        if policy is None:
            db.add(
                UserQuotaPolicy(
                    user_id=str(target.id),
                    rpm_limit=0,
                    daily_token_budget=0,
                    reason=redact_sensitive_text(body.reason)[:500],
                    updated_by=str(actor.id),
                    updated_at=_now_utc(),
                )
            )
        else:
            policy.rpm_limit = 0
            policy.daily_token_budget = 0
            policy.reason = redact_sensitive_text(body.reason)[:500]
            policy.updated_by = str(actor.id)
            policy.updated_at = _now_utc()

    commit_hash = await append_iam_audit_event(
        db,
        actor=actor,
        target_user_id=str(target.id),
        action="KILL_ALL_SESSIONS",
        reason=body.reason,
        diff_summary={
            "revoked_sessions": revoked_count,
            "new_token_version": int(target.token_version),
            "zero_daily_quota": body.zero_daily_quota,
        },
        tier="RESTRICTED",
    )
    await db.commit()
    return IamActionResultResponse(
        status="success",
        action="KILL_ALL_SESSIONS",
        target_user_id=str(target.id),
        token_version=int(target.token_version),
        revoked_sessions_count=revoked_count,
        audit_commitment_hash=commit_hash,
        details={"zero_daily_quota": body.zero_daily_quota},
    )


# ==============================================================================
# 10. POST /users/bulk/dry-run & POST /users/bulk/commit
# ==============================================================================

async def _resolve_bulk_targets(
    db: AsyncSession,
    *,
    action: str,
    target_user_ids: Optional[List[str]],
    min_supported_version_code: Optional[int],
    actor_id: str,
) -> Tuple[List[str], List[str]]:
    if action == "KILL_SESSIONS_BELOW_VERSION":
        assert min_supported_version_code is not None
        res = await db.execute(
            select(UserSession.user_id)
            .where(
                UserSession.revoked_at.is_(None),
                UserSession.app_version_code.is_not(None),
                UserSession.app_version_code < min_supported_version_code,
            )
            .distinct()
        )
        raw_ids = sorted({str(row[0]) for row in res.fetchall()})
    else:
        raw_ids = sorted({str(uid).strip() for uid in (target_user_ids or []) if str(uid).strip()})

    if len(raw_ids) > _MAX_BULK_TARGETS:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail=f"Maximální velikost dávky je {_MAX_BULK_TARGETS} účtů.",
        )

    protected: List[str] = []
    eligible: List[str] = []
    if not raw_ids:
        return [], []

    users = (await db.execute(select(User).where(User.id.in_(raw_ids)))).scalars().all()
    active_admin_ids = {
        str(r[0])
        for r in (
            await db.execute(
                select(User.id).where(
                    User.role == UserRole.ADMIN_OPERATOR.value,
                    User.is_active.is_(True),
                    User.is_approved.is_(True),
                    User.account_status == AccountStatus.ACTIVE.value,
                )
            )
        ).fetchall()
    }
    remaining_admins = set(active_admin_ids)

    for u in sorted(users, key=lambda x: str(x.id)):
        uid = str(u.id)
        if _normalize_status(u) == AccountStatus.DELETED_TOMBSTONE:
            protected.append(uid)
            continue
        if action == "SUSPEND_USERS":
            if uid == actor_id:
                protected.append(uid)
                continue
            if uid in remaining_admins and len(remaining_admins) <= 1:
                protected.append(uid)
                continue
            remaining_admins.discard(uid)
        eligible.append(uid)

    return eligible, protected


@router.post("/users/bulk/dry-run", response_model=BulkActionPreviewResponse)
async def bulk_action_dry_run(
    body: BulkActionDryRunRequest,
    actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    eligible, protected = await _resolve_bulk_targets(
        db,
        action=body.action,
        target_user_ids=body.target_user_ids,
        min_supported_version_code=body.min_supported_version_code,
        actor_id=str(actor.id),
    )
    selection_hash = _hash_token(
        json.dumps(
            {
                "action": body.action,
                "eligible": eligible,
                "min_supported_version_code": body.min_supported_version_code,
            },
            sort_keys=True,
        )
    )
    preview_token = secrets.token_urlsafe(32)
    expires_at = _now_utc() + _BULK_PREVIEW_TTL

    with _bulk_lock:
        _prune_bulk_previews(_now_utc())
        _bulk_previews[preview_token] = {
            "actor_id": str(actor.id),
            "action": body.action,
            "selection_sha256": selection_hash,
            "eligible": eligible,
            "requested_target_user_ids": sorted({str(u).strip() for u in (body.target_user_ids or []) if str(u).strip()}),
            "min_supported_version_code": body.min_supported_version_code,
            "expires_at": expires_at,
        }

    return BulkActionPreviewResponse(
        action=body.action,
        preview_token=preview_token,
        selection_sha256=selection_hash,
        target_count=len(eligible),
        protected_skipped_ids=protected,
        sample_target_ids=eligible[:10],
        expires_at=expires_at,
    )


@router.post("/users/bulk/commit", response_model=IamActionResultResponse)
async def bulk_action_commit(
    body: BulkActionCommitRequest,
    actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    verify_step_up_reauth(actor, body.step_up_password, body.step_up_reauth_token)
    now_utc = _now_utc()
    with _bulk_lock:
        _prune_bulk_previews(now_utc)
        preview = _bulk_previews.get(body.preview_token)
        if preview is None:
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Neplatný nebo expirovaný preview_token.")
        if preview["actor_id"] != str(actor.id) or preview["action"] != body.action:
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="preview_token neodpovídá operátorovi nebo akci.")
        if preview.get("min_supported_version_code") != body.min_supported_version_code:
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="min_supported_version_code neodpovídá náhledu dry-run.")
        if body.target_user_ids is not None:
            submitted_ids = sorted({str(u).strip() for u in body.target_user_ids if str(u).strip()})
            if submitted_ids != preview.get("requested_target_user_ids", []):
                raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="target_user_ids neodpovídá náhledu dry-run.")
        if not hmac.compare_digest(preview["selection_sha256"], body.selection_sha256):
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="selection_sha256 neodpovídá náhledu dry-run.")
        eligible = list(preview["eligible"])
        _bulk_previews.pop(body.preview_token, None)

    affected_count = 0
    revoked_total = 0
    today_utc = now_utc.date()

    for uid in eligible:
        if body.action == "RESET_DAILY_QUOTAS":
            usage = (
                await db.execute(
                    select(UserQuotaUsageDaily).where(
                        UserQuotaUsageDaily.user_id == uid,
                        UserQuotaUsageDaily.usage_date_utc == today_utc,
                    )
                )
            ).scalar_one_or_none()
            if usage is not None:
                usage.requests_count = 0
                usage.prompt_tokens_used = 0
                usage.completion_tokens_used = 0
                usage.total_tokens_used = 0
                usage.blocked_429_count = 0
                usage.updated_at = now_utc
            affected_count += 1
        elif body.action == "KILL_SESSIONS_BELOW_VERSION":
            assert body.min_supported_version_code is not None
            sess_res = await db.execute(
                select(UserSession).where(
                    UserSession.user_id == uid,
                    UserSession.revoked_at.is_(None),
                    UserSession.app_version_code.is_not(None),
                    UserSession.app_version_code < body.min_supported_version_code,
                )
            )
            sessions = sess_res.scalars().all()
            for sess in sessions:
                sess.revoked_at = now_utc
                sess.revoked_by = str(actor.id)
                sess.revoked_reason = redact_sensitive_text(body.reason)[:255]
                revoked_total += 1
            if sessions:
                affected_count += 1
        elif body.action == "SUSPEND_USERS":
            target = await _get_target_user_or_404(db, uid, for_update=True)
            if uid == str(actor.id) or _normalize_status(target) == AccountStatus.DELETED_TOMBSTONE:
                continue
            await _lock_and_check_last_admin(db, target)
            target.is_active = False
            target.account_status = AccountStatus.SUSPENDED.value
            target.status_reason = redact_sensitive_text(body.reason)[:500]
            target.token_version = int(target.token_version or 1) + 1
            target.updated_at = now_utc
            revoked_total += await _revoke_all_user_sessions(
                db,
                user_id=uid,
                revoked_by=str(actor.id),
                reason=f"BULK_SUSPEND: {body.reason}",
            )
            affected_count += 1

    commit_hash = await append_iam_audit_event(
        db,
        actor=actor,
        target_user_id=str(actor.id),
        action=f"BULK_{body.action}",
        reason=body.reason,
        diff_summary={
            "affected_users": affected_count,
            "revoked_sessions": revoked_total,
            "selection_sha256": body.selection_sha256,
        },
        tier="RESTRICTED",
    )
    await db.commit()
    return IamActionResultResponse(
        status="success",
        action=f"BULK_{body.action}",
        target_user_id=str(actor.id),
        revoked_sessions_count=revoked_total,
        audit_commitment_hash=commit_hash,
        details={"affected_users": affected_count},
    )


# ==============================================================================
# 11. GET /approvals, POST /approvals/{id}/approve & /reject (Four-Eyes)
# ==============================================================================

@router.get("/approvals", response_model=List[ApprovalRequestResponse])
async def list_approval_requests(
    status_filter: Optional[ApprovalStatus] = Query(default=None, alias="status"),
    _actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    stmt = select(IamApprovalRequest)
    if status_filter is not None:
        stmt = stmt.where(IamApprovalRequest.status == status_filter.value)
    rows = (await db.execute(stmt.order_by(IamApprovalRequest.created_at.desc()).limit(100))).scalars().all()
    return [_approval_to_response(r) for r in rows]


@router.post("/approvals/{request_id}/approve", response_model=IamActionResultResponse)
async def approve_iam_request(
    request_id: str,
    body: ApprovalDecisionRequest,
    actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    verify_step_up_reauth(actor, body.step_up_password, body.step_up_reauth_token)
    stmt = select(IamApprovalRequest).where(IamApprovalRequest.id == request_id)
    if _dialect_name(db) == "postgresql":
        stmt = stmt.with_for_update()
    req = (await db.execute(stmt)).scalar_one_or_none()
    if req is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Schvalovací žádost nebyla nalezena.")
    if req.status != ApprovalStatus.PENDING.value:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=f"Žádost je již ve stavu {req.status}.")
    if str(req.requested_by) == str(actor.id):
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="FOUR_EYES_VIOLATION: Autor žádosti nemůže schválit vlastní žádost.",
        )

    now_utc = _now_utc()
    if (_as_utc(req.expires_at) or now_utc) <= now_utc:
        req.status = ApprovalStatus.EXPIRED.value
        req.resolved_at = now_utc
        await db.commit()
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Schvalovací žádost již expirovala.")

    target = await _get_target_user_or_404(db, str(req.target_user_id), for_update=True)
    _ensure_not_tombstoned(target)
    payload = dict(req.payload_json or {})
    revoked_count = 0

    if req.action_type == ApprovalActionType.PROMOTE_TO_ADMIN.value:
        target.role = UserRole.ADMIN_OPERATOR.value
        target.token_version = int(target.token_version or 1) + 1
        target.updated_at = now_utc
        revoked_count = await _revoke_all_user_sessions(
            db,
            user_id=str(target.id),
            revoked_by=str(actor.id),
            reason="FOUR_EYES_PROMOTE_TO_ADMIN",
        )
    elif req.action_type == ApprovalActionType.ROLE_CHANGE.value:
        desired_role = _normalize_role(str(payload.get("new_role") or ""))
        if _normalize_role(target.role) == UserRole.ADMIN_OPERATOR and desired_role != UserRole.ADMIN_OPERATOR:
            await _lock_and_check_last_admin(db, target)
        target.role = desired_role.value
        target.token_version = int(target.token_version or 1) + 1
        target.updated_at = now_utc
        revoked_count = await _revoke_all_user_sessions(
            db,
            user_id=str(target.id),
            revoked_by=str(actor.id),
            reason=f"FOUR_EYES_ROLE_CHANGE_{desired_role.value}",
        )
    elif req.action_type == ApprovalActionType.GDPR_ERASE_ADMIN.value:
        if str(actor.id) == str(target.id):
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail="ANTI_SELF_LOCKOUT: Administrátor nemůže schválit výmaz vlastního účtu.",
            )
        await _lock_and_check_last_admin(db, target)
        tombstone_suffix = hashlib.sha256(f"{target.id}:{now_utc.isoformat()}".encode("utf-8")).hexdigest()[:16]
        target.account_status = AccountStatus.DELETED_TOMBSTONE.value
        target.is_active = False
        target.is_approved = False
        target.username = f"tombstone_{tombstone_suffix}"
        target.email = f"tombstone_{tombstone_suffix}@deleted.invalid"
        target.hashed_password = None
        target.google_id = None
        target.capability_scopes = []
        target.failed_login_count = 0
        target.locked_until = None
        target.status_reason = redact_sensitive_text(body.decision_note)[:500]
        target.token_version = int(target.token_version or 1) + 1
        target.anonymized_at = now_utc
        target.updated_at = now_utc
        profile = (
            await db.execute(select(UserProfile).where(UserProfile.user_id == str(target.id)))
        ).scalar_one_or_none()
        if profile is not None:
            profile.avatar_url = None
            profile.birth_date = None
            profile.bio = None
            profile.preferences_json = {}
        revoked_count = await _revoke_all_user_sessions(
            db,
            user_id=str(target.id),
            revoked_by=str(actor.id),
            reason="FOUR_EYES_GDPR_ERASE_ADMIN",
        )
    elif req.action_type in (
        ApprovalActionType.REACTIVATE_ADMIN.value,
        ApprovalActionType.UNLOCK_ADMIN_SECURITY.value,
    ):
        target.account_status = AccountStatus.ACTIVE.value
        target.is_active = True
        target.is_approved = True
        target.failed_login_count = 0
        target.locked_until = None
        target.status_reason = redact_sensitive_text(body.decision_note)[:500]
        target.updated_at = now_utc

    req.approved_by = str(actor.id)
    req.status = ApprovalStatus.APPROVED.value
    req.resolved_at = now_utc

    commit_hash = await append_iam_audit_event(
        db,
        actor=actor,
        target_user_id=str(target.id),
        action=f"APPROVE_{req.action_type}",
        reason=body.decision_note,
        diff_summary={
            "approval_request_id": str(req.id),
            "requested_by": str(req.requested_by),
            "approved_by": str(actor.id),
            "payload": payload,
            "revoked_sessions": revoked_count,
        },
        tier="ESCALATED",
        override_active=True,
    )
    await db.commit()
    return IamActionResultResponse(
        status="approved",
        action=req.action_type,
        target_user_id=str(target.id),
        approval_request_id=str(req.id),
        token_version=int(target.token_version or 1),
        revoked_sessions_count=revoked_count,
        audit_commitment_hash=commit_hash,
    )


@router.post("/approvals/{request_id}/reject", response_model=IamActionResultResponse)
async def reject_iam_request(
    request_id: str,
    body: ApprovalDecisionRequest,
    actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    stmt = select(IamApprovalRequest).where(IamApprovalRequest.id == request_id)
    if _dialect_name(db) == "postgresql":
        stmt = stmt.with_for_update()
    req = (await db.execute(stmt)).scalar_one_or_none()
    if req is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Schvalovací žádost nebyla nalezena.")
    if req.status != ApprovalStatus.PENDING.value:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=f"Žádost je již ve stavu {req.status}.")

    now_utc = _now_utc()
    if str(req.requested_by) != str(actor.id):
        req.approved_by = str(actor.id)
    req.status = ApprovalStatus.REJECTED.value
    req.resolved_at = now_utc

    commit_hash = await append_iam_audit_event(
        db,
        actor=actor,
        target_user_id=str(req.target_user_id),
        action=f"REJECT_{req.action_type}",
        reason=body.decision_note,
        diff_summary={"approval_request_id": str(req.id), "status": ApprovalStatus.REJECTED.value},
    )
    await db.commit()
    return IamActionResultResponse(
        status="rejected",
        action=req.action_type,
        target_user_id=str(req.target_user_id),
        approval_request_id=str(req.id),
        audit_commitment_hash=commit_hash,
    )


# ==============================================================================
# 12. POST/GET /users/{user_id}/notes — interní operátorské štítky (bez G2 scoringu)
# ==============================================================================

@router.post("/users/{user_id}/notes", response_model=SecurityNoteResponse, status_code=status.HTTP_201_CREATED)
async def create_user_security_note(
    user_id: str,
    body: SecurityNoteCreateRequest,
    actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    await _get_target_user_or_404(db, user_id)
    note = UserSecurityNote(
        id=str(uuid.uuid4()),
        user_id=user_id,
        author_id=str(actor.id),
        tag=body.tag.value if body.tag else None,
        note_text=redact_sensitive_text(body.note_text)[:1000],
        created_at=_now_utc(),
    )
    db.add(note)
    await append_iam_audit_event(
        db,
        actor=actor,
        target_user_id=user_id,
        action="ADD_SECURITY_NOTE",
        reason=f"Operator note tag={note.tag or 'NONE'}",
        diff_summary={"note_id": str(note.id), "tag": note.tag},
    )
    await db.commit()
    return SecurityNoteResponse(
        id=str(note.id),
        user_id=str(note.user_id),
        author_id=str(note.author_id),
        tag=SecurityNoteTag(note.tag) if note.tag else None,
        note_text=note.note_text,
        created_at=_as_utc(note.created_at) or _now_utc(),
    )


@router.get("/users/{user_id}/notes", response_model=List[SecurityNoteResponse])
async def list_user_security_notes(
    user_id: str,
    _actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    await _get_target_user_or_404(db, user_id)
    rows = (
        await db.execute(
            select(UserSecurityNote)
            .where(UserSecurityNote.user_id == user_id)
            .order_by(UserSecurityNote.created_at.desc())
            .limit(100)
        )
    ).scalars().all()
    return [
        SecurityNoteResponse(
            id=str(n.id),
            user_id=str(n.user_id),
            author_id=str(n.author_id),
            tag=SecurityNoteTag(n.tag) if n.tag else None,
            note_text=redact_sensitive_text(n.note_text),
            created_at=_as_utc(n.created_at) or _now_utc(),
        )
        for n in rows
    ]


# ==============================================================================
# 13. GET /users/{user_id}/gdpr-export
# ==============================================================================

@router.get("/users/{user_id}/gdpr-export", response_model=GdprExportResponse)
async def admin_gdpr_export(
    user_id: str,
    actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    target = await _get_target_user_or_404(db, user_id)
    profile = (
        await db.execute(select(UserProfile).where(UserProfile.user_id == user_id))
    ).scalar_one_or_none()
    sessions_rows = (
        await db.execute(select(UserSession).where(UserSession.user_id == user_id))
    ).scalars().all()
    policy = (
        await db.execute(select(UserQuotaPolicy).where(UserQuotaPolicy.user_id == user_id))
    ).scalar_one_or_none()
    consents = (
        await db.execute(select(UserConsentRecord).where(UserConsentRecord.user_id == user_id))
    ).scalars().all()
    convs = (
        await db.execute(select(Conversation).where(Conversation.user_id == user_id))
    ).scalars().all()
    msg_count = int(
        (await db.execute(select(func.count(Message.id)).where(Message.user_id == user_id))).scalar_one() or 0
    )
    goals = (await db.execute(select(GoalRecord).where(GoalRecord.user_id == user_id))).scalars().all()
    ledger = (
        await db.execute(
            select(ZkAuditLedgerEntry)
            .where(ZkAuditLedgerEntry.user_id == user_id)
            .order_by(ZkAuditLedgerEntry.seq_id.asc())
        )
    ).scalars().all()

    await append_iam_audit_event(
        db,
        actor=actor,
        target_user_id=user_id,
        action="GDPR_DATA_EXPORT",
        reason="GDPR Art. 15 administrative data export",
        diff_summary={"conversations_count": len(convs), "messages_count": msg_count},
    )
    await db.commit()

    return GdprExportResponse(
        gdpr_article="15",
        exported_at_utc=_now_utc(),
        user={
            "id": str(target.id),
            "username": target.username,
            "email_masked": mask_email(target.email),
            "role": target.role,
            "account_status": _normalize_status(target).value,
            "created_at": _as_utc(target.created_at).isoformat() if target.created_at else None,
        },
        profile={
            "avatar_url": profile.avatar_url if profile else None,
            "bio": profile.bio if profile else None,
            "preferences_json": (profile.preferences_json or {}) if profile else {},
        },
        sessions=[_session_to_response(s) for s in sessions_rows],
        quota_policy=(
            {
                "rpm_limit": policy.rpm_limit,
                "daily_token_budget": policy.daily_token_budget,
                "max_payload_bytes": policy.max_payload_bytes,
                "allowed_models": policy.allowed_models_json,
                "boost_expires_at": _as_utc(policy.boost_expires_at).isoformat() if policy.boost_expires_at else None,
            }
            if policy
            else None
        ),
        consents=[
            {
                "id": str(c.id),
                "policy_version": c.policy_version,
                "consent_type": c.consent_type,
                "granted": bool(c.granted),
                "recorded_at": _as_utc(c.recorded_at).isoformat() if c.recorded_at else None,
            }
            for c in consents
        ],
        conversations=[
            {
                "id": str(c.id),
                "title": c.title,
                "ontology_domain": c.ontology_domain,
                "created_at": _as_utc(c.created_at).isoformat() if c.created_at else None,
            }
            for c in convs
        ],
        messages_count=msg_count,
        goals=[{"id": str(g.id), "title": g.title, "status": g.status} for g in goals],
        audit_ledger_commitments=[
            {
                "seq_id": int(a.seq_id),
                "tier": str(a.tier),
                "commitment_hash": str(a.commitment_hash),
                "created_at": _as_utc(a.created_at).isoformat() if a.created_at else None,
            }
            for a in ledger
        ],
    )


# ==============================================================================
# 14. POST /users/{user_id}/gdpr-erase — Tombstone anonymizace (bez DELETE users)
# ==============================================================================

@router.post("/users/{user_id}/gdpr-erase", response_model=IamActionResultResponse)
async def admin_gdpr_erase_tombstone(
    user_id: str,
    body: GdprEraseRequest,
    actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    verify_step_up_reauth(actor, body.step_up_password, body.step_up_reauth_token)
    target = await _get_target_user_or_404(db, user_id, for_update=True)

    if str(actor.id) == str(target.id):
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="ANTI_SELF_LOCKOUT: Administrátor nemůže anonymizovat vlastní aktivní účet.",
        )

    await _lock_and_check_last_admin(db, target)

    current_status = _normalize_status(target)
    if current_status == AccountStatus.DELETED_TOMBSTONE:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Účet je již anonymizován (DELETED_TOMBSTONE).")

    if _normalize_role(target.role) == UserRole.ADMIN_OPERATOR:
        approval = IamApprovalRequest(
            id=str(uuid.uuid4()),
            target_user_id=str(target.id),
            requested_by=str(actor.id),
            action_type=ApprovalActionType.GDPR_ERASE_ADMIN.value,
            payload_json={"previous_status": current_status.value, "confirm_tombstone": True},
            status=ApprovalStatus.PENDING.value,
            reason=redact_sensitive_text(body.reason),
            ticket_ref=body.ticket_ref,
            expires_at=_now_utc() + timedelta(hours=24),
        )
        db.add(approval)
        commit_hash = await append_iam_audit_event(
            db,
            actor=actor,
            target_user_id=str(target.id),
            action="REQUEST_GDPR_ERASE_ADMIN",
            reason=body.reason,
            diff_summary={"previous_status": current_status.value, "approval_action": ApprovalActionType.GDPR_ERASE_ADMIN.value},
            tier="ESCALATED",
        )
        await db.commit()
        return IamActionResultResponse(
            status="approval_required",
            action="GDPR_ERASE",
            target_user_id=str(target.id),
            approval_required=True,
            approval_request_id=str(approval.id),
            token_version=int(target.token_version or 1),
            audit_commitment_hash=commit_hash,
            details={"previous_status": current_status.value},
        )

    now_utc = _now_utc()
    tombstone_suffix = hashlib.sha256(f"{target.id}:{now_utc.isoformat()}".encode("utf-8")).hexdigest()[:16]

    # Anonymizace PII (nikdy DELETE FROM users, zachování integrity zk_audit_ledger řetězce)
    target.account_status = AccountStatus.DELETED_TOMBSTONE.value
    target.is_active = False
    target.is_approved = False
    target.username = f"tombstone_{tombstone_suffix}"
    target.email = f"tombstone_{tombstone_suffix}@deleted.invalid"
    target.hashed_password = None
    target.google_id = None
    target.capability_scopes = []
    target.failed_login_count = 0
    target.locked_until = None
    target.status_reason = redact_sensitive_text(body.reason)[:500]
    target.token_version = int(target.token_version or 1) + 1
    target.anonymized_at = now_utc
    target.updated_at = now_utc

    profile = (
        await db.execute(select(UserProfile).where(UserProfile.user_id == str(target.id)))
    ).scalar_one_or_none()
    if profile is not None:
        profile.avatar_url = None
        profile.birth_date = None
        profile.bio = None
        profile.preferences_json = {}

    revoked_count = await _revoke_all_user_sessions(
        db,
        user_id=str(target.id),
        revoked_by=str(actor.id),
        reason="GDPR_TOMBSTONE_ERASURE",
    )

    commit_hash = await append_iam_audit_event(
        db,
        actor=actor,
        target_user_id=str(target.id),
        action="GDPR_TOMBSTONE_ERASE",
        reason=body.reason,
        diff_summary={
            "previous_status": current_status.value,
            "new_status": AccountStatus.DELETED_TOMBSTONE.value,
            "pii_anonymized": True,
            "ledger_chain_preserved": True,
            "revoked_sessions": revoked_count,
        },
        tier="RESTRICTED",
    )
    await db.commit()
    return IamActionResultResponse(
        status="tombstoned",
        action="GDPR_ERASE",
        target_user_id=str(target.id),
        token_version=int(target.token_version),
        revoked_sessions_count=revoked_count,
        audit_commitment_hash=commit_hash,
        details={
            "account_status": AccountStatus.DELETED_TOMBSTONE.value,
            "ledger_chain_preserved": True,
        },
    )


# ==============================================================================
# 15. POST /users/{user_id}/incident-lockdown — jednokrokový incident playbook
# ==============================================================================

@router.post("/users/{user_id}/incident-lockdown", response_model=IamActionResultResponse)
async def incident_lockdown_user(
    user_id: str,
    body: IncidentLockdownRequest,
    actor: User = Depends(require_human_admin_operator),
    db: AsyncSession = Depends(get_db),
):
    verify_step_up_reauth(actor, body.step_up_password, body.step_up_reauth_token)
    target = await _get_target_user_or_404(db, user_id, for_update=True)
    _ensure_not_tombstoned(target)

    if str(actor.id) == str(target.id):
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="ANTI_SELF_LOCKOUT: Nelze spustit incident lockdown nad vlastním účtem.",
        )

    await _lock_and_check_last_admin(db, target)
    now_utc = _now_utc()
    was_admin = _normalize_role(target.role) == UserRole.ADMIN_OPERATOR

    target.account_status = AccountStatus.LOCKED_SECURITY.value
    target.is_active = False
    target.token_version = int(target.token_version or 1) + 1
    target.status_reason = redact_sensitive_text(body.reason)[:500]
    target.updated_at = now_utc

    revoked_count = await _revoke_all_user_sessions(
        db,
        user_id=str(target.id),
        revoked_by=str(actor.id),
        reason=f"INCIDENT_LOCKDOWN: {body.reason}",
    )

    policy = (
        await db.execute(select(UserQuotaPolicy).where(UserQuotaPolicy.user_id == str(target.id)))
    ).scalar_one_or_none()
    if policy is None:
        db.add(
            UserQuotaPolicy(
                user_id=str(target.id),
                rpm_limit=0,
                daily_token_budget=0,
                reason=redact_sensitive_text(body.reason)[:500],
                updated_by=str(actor.id),
                updated_at=now_utc,
            )
        )
    else:
        policy.rpm_limit = 0
        policy.daily_token_budget = 0
        policy.reason = redact_sensitive_text(body.reason)[:500]
        policy.updated_by = str(actor.id)
        policy.updated_at = now_utc

    commit_hash = await append_iam_audit_event(
        db,
        actor=actor,
        target_user_id=str(target.id),
        action="INCIDENT_LOCKDOWN",
        reason=body.reason,
        diff_summary={
            "account_status": AccountStatus.LOCKED_SECURITY.value,
            "token_version": int(target.token_version),
            "revoked_sessions": revoked_count,
            "daily_quota_zeroed": True,
            "vault_rotation_recommended": was_admin,
        },
        tier="ESCALATED",
    )
    await db.commit()
    return IamActionResultResponse(
        status="locked_down",
        action="INCIDENT_LOCKDOWN",
        target_user_id=str(target.id),
        token_version=int(target.token_version),
        revoked_sessions_count=revoked_count,
        vault_rotation_recommended=was_admin,
        audit_commitment_hash=commit_hash,
        details={
            "account_status": AccountStatus.LOCKED_SECURITY.value,
            "daily_token_budget": 0,
            "rpm_limit": 0,
        },
    )
