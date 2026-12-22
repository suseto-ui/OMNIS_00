from __future__ import annotations

import logging
import uuid
from datetime import datetime, timezone

from fastapi import APIRouter, Depends, HTTPException, status
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from backend.auth_router import get_current_user
from backend.config import is_production_env
from backend.database import DatabaseUnavailableError, get_db, is_mock_session, set_pg_rls_context
from backend.models import AuditLog, User
from backend.security.in_memory_store import fs_delete_doc, fs_list_collection, fs_set_doc

router = APIRouter(prefix="/api/admin", tags=["Administration"])
logger = logging.getLogger("omnis.admin")

ALLOWED_ROLES = {"STANDARD_USER", "ADMIN_OPERATOR", "AUDITOR"}


async def get_current_admin(
    current_user: User = Depends(get_current_user),
) -> User:
    if not current_user.is_active or current_user.role != "ADMIN_OPERATOR":
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Vyžadována oprávnění ADMIN_OPERATOR.",
        )
    return current_user


def _normalize_target_email(target_email: str) -> str:
    clean = (target_email or "").strip().lower()
    if not clean or "@" not in clean:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Neplatná e-mailová adresa uživatele.",
        )
    return clean


@router.post("/set-role")
async def set_user_role(
    target_email: str,
    new_role: str,
    current_admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
):
    if new_role not in ALLOWED_ROLES:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Neplatná role.",
        )

    clean_email = _normalize_target_email(target_email)
    current_admin_email = (current_admin.email or "").strip().lower()
    if clean_email == current_admin_email and new_role != "ADMIN_OPERATOR":
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Administrátor nemůže odebrat roli ADMIN_OPERATOR sám sobě.",
        )

    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        users = fs_list_collection("users")
        matched = next((u for u in users if str(u.get("email", "")).lower() == clean_email), None)
        if not matched:
            raise HTTPException(status_code=404, detail="Uživatel nebyl nalezen.")
        old_role = matched.get("role", "STANDARD_USER")
        if str(matched.get("account_status") or "").upper() == "DELETED_TOMBSTONE":
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Účet byl anonymizován (DELETED_TOMBSTONE).")
        if old_role == "ADMIN_OPERATOR" and new_role != "ADMIN_OPERATOR":
            admin_count = sum(
                1
                for u in users
                if u.get("role") == "ADMIN_OPERATOR"
                and u.get("is_active", True)
                and u.get("is_approved", True)
                and str(u.get("account_status") or "ACTIVE").upper() == "ACTIVE"
            )
            if admin_count <= 1:
                raise HTTPException(
                    status_code=status.HTTP_403_FORBIDDEN,
                    detail="Nelze odebrat roli poslednímu aktivnímu administrátorovi.",
                )
        matched["role"] = new_role
        if old_role != new_role:
            matched["token_version"] = int(matched.get("token_version", 1) or 1) + 1
        fs_set_doc("users", str(matched["id"]), matched, merge=True)
        fs_set_doc(
            "audit_logs",
            str(uuid.uuid4()),
            {
                "actor_email": current_admin.email,
                "target_email": "[REDACTED_PII]",
                "action": "UPDATE_ROLE",
                "details": {"old_role": old_role, "new_role": new_role},
                "timestamp": datetime.now(timezone.utc).isoformat(),
            },
        )
        return {"status": "success", "message": f"Role uživatele {matched.get('email')} byla změněna na {new_role}."}

    await set_pg_rls_context(db, str(current_admin.id), current_admin.role)
    result = await db.execute(select(User).where(func.lower(User.email) == clean_email))
    user = result.scalar_one_or_none()

    if not user:
        raise HTTPException(status_code=404, detail="Uživatel nebyl nalezen.")
    if str(getattr(user, "account_status", "") or "").upper() == "DELETED_TOMBSTONE":
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Účet byl anonymizován (DELETED_TOMBSTONE).")

    old_role = user.role
    if old_role == "ADMIN_OPERATOR" and new_role != "ADMIN_OPERATOR":
        cnt_res = await db.execute(
            select(func.count(User.id)).where(
                User.role == "ADMIN_OPERATOR",
                User.is_active.is_(True),
                User.is_approved.is_(True),
                User.account_status == "ACTIVE",
            )
        )
        if int(cnt_res.scalar_one() or 0) <= 1:
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail="Nelze odebrat roli poslednímu aktivnímu administrátorovi.",
            )

    user.role = new_role
    if old_role != new_role:
        from backend.models_iam import UserSession

        user.token_version = int(getattr(user, "token_version", 1) or 1) + 1
        user.updated_at = datetime.now(timezone.utc)
        active_sessions = (
            await db.execute(
                select(UserSession).where(UserSession.user_id == str(user.id), UserSession.revoked_at.is_(None))
            )
        ).scalars().all()
        now_utc = datetime.now(timezone.utc)
        for sess in active_sessions:
            sess.revoked_at = now_utc
            sess.revoked_by = str(current_admin.id)
            sess.revoked_reason = f"LEGACY_SET_ROLE_{old_role}_TO_{new_role}"

    audit = AuditLog(
        actor_email=current_admin.email,
        target_email=user.email,
        action="UPDATE_ROLE",
        details={"old_role": old_role, "new_role": new_role, "token_version": int(getattr(user, "token_version", 1) or 1)},
    )
    db.add(audit)

    try:
        await db.commit()
    except Exception:
        await db.rollback()
        raise
    logger.info("Role uživatele %s změněna z %s na %s administrátorem %s", user.id, old_role, new_role, current_admin.id)

    return {"status": "success", "message": f"Role uživatele {user.email} byla změněna na {new_role}."}


@router.get("/pending-users")
async def get_pending_users(
    current_admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
):
    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        pending = [u for u in fs_list_collection("users") if not bool(u.get("is_approved", False))]
        pending.sort(key=lambda u: str(u.get("created_at") or ""), reverse=True)
        return [
            {
                "id": u.get("id"),
                "username": u.get("username"),
                "email": u.get("email"),
                "created_at": u.get("created_at"),
                "role": u.get("role", "STANDARD_USER"),
            }
            for u in pending
        ]

    await set_pg_rls_context(db, str(current_admin.id), current_admin.role)
    result = await db.execute(
        select(User)
        .where(User.is_approved.is_(False))
        .order_by(User.created_at.desc())
    )
    users = result.scalars().all()
    return [
        {
            "id": u.id,
            "username": u.username,
            "email": u.email,
            "created_at": u.created_at.isoformat() if u.created_at else None,
            "role": u.role,
        }
        for u in users
    ]


@router.post("/approve-user")
async def approve_user(
    target_email: str,
    current_admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
):
    clean_email = _normalize_target_email(target_email)
    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        users = fs_list_collection("users")
        matched = next((u for u in users if str(u.get("email", "")).lower() == clean_email), None)
        if not matched:
            raise HTTPException(status_code=404, detail="Uživatel nebyl nalezen.")
        if str(matched.get("account_status") or "").upper() == "DELETED_TOMBSTONE":
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Účet byl anonymizován (DELETED_TOMBSTONE).")
        matched["is_approved"] = True
        matched["is_active"] = True
        matched["account_status"] = "ACTIVE"
        fs_set_doc("users", str(matched["id"]), matched, merge=True)
        fs_set_doc(
            "audit_logs",
            str(uuid.uuid4()),
            {
                "actor_email": current_admin.email,
                "target_email": matched.get("email"),
                "action": "APPROVE_USER",
                "details": {"approved_by": str(current_admin.id)},
                "timestamp": datetime.now(timezone.utc).isoformat(),
            },
        )
        return {"status": "success", "message": f"Uživatel {matched.get('email')} byl schválen a aktivován."}

    await set_pg_rls_context(db, str(current_admin.id), current_admin.role)
    result = await db.execute(select(User).where(func.lower(User.email) == clean_email))
    user = result.scalar_one_or_none()
    if not user:
        raise HTTPException(status_code=404, detail="Uživatel nebyl nalezen.")
    if str(getattr(user, "account_status", "") or "").upper() == "DELETED_TOMBSTONE":
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Účet byl anonymizován (DELETED_TOMBSTONE).")

    user.is_approved = True
    user.is_active = True
    user.account_status = "ACTIVE"
    user.failed_login_count = 0
    user.locked_until = None
    user.updated_at = datetime.now(timezone.utc)

    audit = AuditLog(
        actor_email=current_admin.email,
        target_email=user.email,
        action="APPROVE_USER",
        details={"approved_by": str(current_admin.id)},
    )
    db.add(audit)
    try:
        await db.commit()
    except Exception:
        await db.rollback()
        raise
    logger.info("Uživatel %s schválen administrátorem %s", user.id, current_admin.id)
    return {"status": "success", "message": f"Uživatel {user.email} byl schválen a aktivován."}


@router.post("/reject-user")
async def reject_user(
    target_email: str,
    current_admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
):
    clean_email = _normalize_target_email(target_email)
    if clean_email == (current_admin.email or "").strip().lower():
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Nelze zamítnout nebo smazat účet aktuálně přihlášeného administrátora.",
        )

    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        users = fs_list_collection("users")
        matched = next((u for u in users if str(u.get("email", "")).lower() == clean_email), None)
        if not matched:
            raise HTTPException(status_code=404, detail="Uživatel nebyl nalezen.")
        if str(matched.get("role") or "").upper() == "ADMIN_OPERATOR":
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail="Účet ADMIN_OPERATOR nelze zamítnout přes legacy /reject-user.",
            )
        fs_set_doc(
            "audit_logs",
            str(uuid.uuid4()),
            {
                "actor_email": current_admin.email,
                "target_email": matched.get("email"),
                "action": "REJECT_USER",
                "details": {"rejected_by": str(current_admin.id)},
                "timestamp": datetime.now(timezone.utc).isoformat(),
            },
        )
        fs_delete_doc("users", str(matched["id"]))
        return {"status": "success", "message": f"Žádost uživatele {matched.get('email')} byla zamítnuta."}

    await set_pg_rls_context(db, str(current_admin.id), current_admin.role)
    result = await db.execute(select(User).where(func.lower(User.email) == clean_email))
    user = result.scalar_one_or_none()
    if not user:
        raise HTTPException(status_code=404, detail="Uživatel nebyl nalezen.")
    if str(user.role or "").upper() == "ADMIN_OPERATOR":
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Účet ADMIN_OPERATOR nelze odstranit přes legacy /reject-user.",
        )
    if str(getattr(user, "account_status", "") or "").upper() == "DELETED_TOMBSTONE":
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Účet je již anonymizován (DELETED_TOMBSTONE).")

    audit = AuditLog(
        actor_email=current_admin.email,
        target_email=user.email,
        action="REJECT_USER",
        details={"rejected_by": str(current_admin.id)},
    )
    db.add(audit)

    from backend.models import ZkAuditLedgerEntry
    has_ledger = (
        await db.execute(
            select(ZkAuditLedgerEntry.seq_id).where(ZkAuditLedgerEntry.user_id == str(user.id)).limit(1)
        )
    ).scalar_one_or_none()
    if has_ledger is not None:
        user.account_status = "DELETED_TOMBSTONE"
        user.is_active = False
        user.is_approved = False
        user.token_version = int(getattr(user, "token_version", 1) or 1) + 1
        user.anonymized_at = datetime.now(timezone.utc)
        user.updated_at = datetime.now(timezone.utc)
    else:
        await db.delete(user)

    try:
        await db.commit()
    except Exception:
        await db.rollback()
        raise
    logger.info("Uživatel %s zamítnut administrátorem %s", user.id, current_admin.id)
    return {"status": "success", "message": f"Žádost uživatele {user.email} byla zamítnuta."}
