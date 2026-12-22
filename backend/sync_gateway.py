"""
OMNIS by Suseto — Sync Gateway Router
Poskytuje zabezpečené REST API endpointy pro idempotentní synchronizaci zpráv,
paměťových fragmentů, 8D telemetrie a Transactional Outbox dávek mezi Android klientem
a PostgreSQL 17 (pgvector + Apache AGE + ElectricSQL 1.8.1) v Non-GCP architektuře.
"""

from __future__ import annotations

import json
import logging
import time
from typing import Any, Dict, List, Optional

from fastapi import APIRouter, Depends, Header, HTTPException, status
from pydantic import BaseModel, Field
from sqlalchemy import select, text
from sqlalchemy.ext.asyncio import AsyncSession

import backend.database as db_module
from backend.database import get_db, is_mock_session
from backend.models import (
    OmnisSyncMemory,
    OmnisSyncMessage,
    OmnisSyncTelemetry,
    SyncOutboxReceipt,
)
from backend.schemas.base import (
    SyncMemoryItem,
    SyncMemoryRequest as SyncMemoryBatchRequest,
    SyncMessageItem,
    SyncMessagesRequest as SyncMessagesBatchRequest,
    SyncTelemetryItem,
    SyncTelemetryRequest as SyncTelemetryBatchRequest,
)
from backend.security import AuthenticatedCaller, verify_omnis_auth
from backend.security.in_memory_store import fs_get_doc, fs_set_doc

logger = logging.getLogger("omnis.sync_gateway")

sync_router = APIRouter(tags=["Sync Gateway"])

__all__ = [
    "HealthResponse",
    "SyncMemoryBatchRequest",
    "SyncMemoryItem",
    "SyncMessageItem",
    "SyncMessagesBatchRequest",
    "SyncOutboxBatchRequest",
    "SyncOutboxBatchResponse",
    "SyncOutboxItem",
    "SyncResponse",
    "SyncTelemetryBatchRequest",
    "SyncTelemetryItem",
    "sync_router",
    "verify_gateway_auth",
]


# ==========================================================
# Autentizační závislost pro synchronizační bránu
# ==========================================================

async def verify_gateway_auth(
    authorization: Optional[str] = Header(None),
    x_omnis_api_key: Optional[str] = Header(None, alias="X-OMNIS-API-KEY"),
    db: AsyncSession = Depends(get_db),
) -> AuthenticatedCaller:
    """
    Ověřuje volajícího přes OMNIS Gateway Guard (verify_omnis_auth)
    pomocí OMNIS_SYNC_API_KEY nebo interního OMNIS JWT tokenu.
    """
    return await verify_omnis_auth(
        authorization=authorization,
        x_omnis_api_key=x_omnis_api_key,
        db=db,
    )


# ==========================================================
# Pydantic Schémata pro Outbox & Gateway Health (sdílená sync schémata v backend.schemas.base)
# ==========================================================


class SyncOutboxItem(BaseModel):
    idempotency_key: str = Field(..., min_length=8, max_length=128)
    entity_type: str = Field(..., min_length=1, max_length=64)
    entity_id: int
    session_id: str = "thread_main"
    sequence_number: int = 0
    payload_json: str = "{}"
    created_at: int = Field(default_factory=lambda: int(time.time() * 1000))


class SyncOutboxBatchRequest(BaseModel):
    items: List[SyncOutboxItem] = Field(default_factory=list)
    client_version: Optional[str] = "4.5.0"


class SyncOutboxBatchResponse(BaseModel):
    status: str = "SUCCESS"
    synced_count: int
    deduplicated_count: int = 0
    accepted_keys: List[str] = Field(default_factory=list)
    message: str
    server_timestamp: int = Field(default_factory=lambda: int(time.time() * 1000))


class SyncResponse(BaseModel):
    status: str = "SUCCESS"
    synced_count: int
    message: str
    server_timestamp: int = Field(default_factory=lambda: int(time.time() * 1000))


class HealthResponse(BaseModel):
    status: str
    database: str
    service: str = "O.M.N.I.S. Core REST Gateway"
    version: str = "4.5.0"
    database_url_configured: bool
    connection_pool: Dict[str, Any]
    timestamp: int = Field(default_factory=lambda: int(time.time() * 1000))


async def _insert_receipt_idempotent(
    db: AsyncSession,
    receipt_values: Dict[str, Any],
) -> bool:
    """
    Vloží potvrzení Transactional Outboxu pomocí ON CONFLICT (idempotency_key) DO NOTHING.
    Vrací True, pokud byl záznam nově vložen; False při opakovaném doručení (deduplikace).
    """
    key = receipt_values["idempotency_key"]
    if is_mock_session(db):
        from backend.config import is_production_env
        if is_production_env():
            raise db_module.DatabaseUnavailableError("Database unavailable in production for sync outbox.")
        if fs_get_doc("sync_outbox_receipts", key) is not None:
            return False
        fs_set_doc("sync_outbox_receipts", key, receipt_values, merge=False)
        return True

    bind = getattr(db, "bind", None)
    dialect_name = getattr(getattr(bind, "dialect", None), "name", "")

    if dialect_name == "postgresql":
        from sqlalchemy.dialects.postgresql import insert as pg_insert
        stmt = (
            pg_insert(SyncOutboxReceipt)
            .values(**receipt_values)
            .on_conflict_do_nothing(index_elements=["idempotency_key"])
            .returning(SyncOutboxReceipt.idempotency_key)
        )
        res = await db.execute(stmt)
        return res.scalar_one_or_none() is not None

    if dialect_name == "sqlite":
        from sqlalchemy.dialects.sqlite import insert as sqlite_insert
        stmt = (
            sqlite_insert(SyncOutboxReceipt)
            .values(**receipt_values)
            .on_conflict_do_nothing(index_elements=["idempotency_key"])
        )
        res = await db.execute(stmt)
        return bool(getattr(res, "rowcount", 1))

    existing = await db.execute(
        select(SyncOutboxReceipt).where(SyncOutboxReceipt.idempotency_key == key)
    )
    if existing.scalar_one_or_none() is not None:
        return False
    db.add(SyncOutboxReceipt(**receipt_values))
    return True


# ==========================================================
# Health & Connection Check Endpointy
# ==========================================================

@sync_router.get("/health", response_model=HealthResponse)
@sync_router.get("/api/health", response_model=HealthResponse)
@sync_router.get("/api/v1/health", response_model=HealthResponse)
@sync_router.get("/sync/health/ping", response_model=HealthResponse)
@sync_router.get("/api/sync/health/ping", response_model=HealthResponse)
@sync_router.get("/api/v1/sync/health/ping", response_model=HealthResponse)
async def health_ping(db: AsyncSession = Depends(get_db)):
    """Rychlý diagnostický test spojení s PostgreSQL databází a stavu connection poolu."""
    is_db_connected = False
    error_detail = None
    try:
        res = await db.execute(text("SELECT 1"))
        if res:
            is_db_connected = True
    except Exception as e:
        logger.warning(f"Chyba při pingu databáze: {e}")
        error_detail = str(e)

    from backend.config import is_production_env

    db_status = "CONNECTED" if is_db_connected else ("DISCONNECTED" if error_detail else "STANDBY (MOCK/LOCAL)")

    db_url = db_module.DATABASE_URL
    healthy_in_env = is_db_connected or (not db_url and not is_production_env())
    return HealthResponse(
        status="HEALTHY" if healthy_in_env else "DEGRADED",
        database=db_status,
        database_url_configured=bool(db_url),
        connection_pool={
            "pool_size": 10,
            "max_overflow": 10,
            "timeout_seconds": 30,
            "engine": "SQLAlchemy AsyncEngine (asyncpg)",
        },
    )


# ==========================================================
# Idempotentní Transactional Outbox Dávková Synchronizace
# ==========================================================

@sync_router.post("/api/v1/sync/batch", response_model=SyncOutboxBatchResponse)
async def sync_outbox_batch(
    payload: SyncOutboxBatchRequest,
    db: AsyncSession = Depends(get_db),
    caller: AuthenticatedCaller = Depends(verify_gateway_auth),
):
    """
    Idempotentní příjem Transactional Outbox položek z Android klienta.
    Opakované doručení se stejným idempotency_key je bezpečně deduplikováno.
    """
    from backend.database import set_pg_rls_context

    await set_pg_rls_context(db, caller.uid, "ADMIN_OPERATOR" if caller.is_admin else "STANDARD_USER")
    synced = 0
    deduplicated = 0
    accepted_keys: List[str] = []

    try:
        for item in payload.items:
            inserted = await _insert_receipt_idempotent(
                db,
                {
                    "idempotency_key": item.idempotency_key,
                    "entity_type": item.entity_type,
                    "entity_id": item.entity_id,
                    "session_id": item.session_id,
                    "caller_uid": caller.uid,
                },
            )
            accepted_keys.append(item.idempotency_key)
            if not inserted:
                deduplicated += 1
                continue

            try:
                body = json.loads(item.payload_json or "{}")
            except (TypeError, ValueError) as exc:
                await db.rollback()
                raise HTTPException(
                    status_code=status.HTTP_400_BAD_REQUEST,
                    detail=f"Neplatný JSON payload u outbox položky '{item.idempotency_key}'.",
                ) from exc
            if not isinstance(body, dict):
                await db.rollback()
                raise HTTPException(
                    status_code=status.HTTP_400_BAD_REQUEST,
                    detail=f"Outbox položka '{item.idempotency_key}' musí obsahovat JSON objekt.",
                )

            if item.entity_type.strip().lower() == "omnis_message":
                is_user_caller = caller.auth_method == "jwt"
                if is_user_caller:
                    existing_res = await db.execute(
                        select(OmnisSyncMessage).where(OmnisSyncMessage.id == item.entity_id)
                    )
                    existing_msg = existing_res.scalar_one_or_none()
                    if existing_msg is not None and existing_msg.user_name != caller.uid and not caller.is_admin:
                        raise HTTPException(
                            status_code=status.HTTP_403_FORBIDDEN,
                            detail="Nelze přepsat synchronizovanou zprávu jiného uživatele.",
                        )
                resolved_user_name = (
                    caller.uid
                    if is_user_caller
                    else str(body.get("userName") if "userName" in body else body.get("user_name", caller.uid))
                )
                msg = OmnisSyncMessage(
                    id=item.entity_id,
                    idempotency_key=item.idempotency_key,
                    role=str(body.get("role", "user")),
                    content=str(body.get("content", "")),
                    cognitive_process=str(body.get("cognitiveProcess") if "cognitiveProcess" in body else body.get("cognitive_process", "")),
                    follow_up_questions=str(body.get("followUpQuestions") if "followUpQuestions" in body else body.get("follow_up_questions", "")),
                    val_sys=float(body.get("valSys") if "valSys" in body else body.get("val_sys", 0.5)),
                    val_econ=float(body.get("valEcon") if "valEcon" in body else body.get("val_econ", 0.5)),
                    val_psych=float(body.get("valPsych") if "valPsych" in body else body.get("val_psych", 0.5)),
                    val_eco=float(body.get("valEco") if "valEco" in body else body.get("val_eco", 0.5)),
                    val_law=float(body.get("valLaw") if "valLaw" in body else body.get("val_law", 0.5)),
                    val_sec=float(body.get("valSec") if "valSec" in body else body.get("val_sec", 0.5)),
                    val_phys=float(body.get("valPhys") if "valPhys" in body else body.get("val_phys", 0.5)),
                    val_soc=float(body.get("valSoc") if "valSoc" in body else body.get("val_soc", 0.5)),
                    composite_score=float(body.get("compositeScore") if "compositeScore" in body else body.get("composite_score", 0.5)),
                    domain=str(body.get("domain", "SYSTEMS_INTELLIGENCE")),
                    attached_image_path=body.get("attachedImagePath") if "attachedImagePath" in body else body.get("attached_image_path"),
                    timestamp=int(body.get("timestamp", item.created_at)),
                    defense_tier=str(body.get("defenseTier") if "defenseTier" in body else body.get("defense_tier", "APPROVED")),
                    defense_notes=str(body.get("defenseNotes") if "defenseNotes" in body else body.get("defense_notes", "")),
                    q_omnis_index=float(body.get("qOmnisIndex") if "qOmnisIndex" in body else body.get("q_omnis_index", 0.5)),
                    quality_tier=str(body.get("qualityTier") if "qualityTier" in body else body.get("quality_tier", "VERIFIED")),
                    confidence_score=float(body.get("confidenceScore") if "confidenceScore" in body else body.get("confidence_score", 0.5)),
                    reliability_status=str(body.get("reliabilityStatus") if "reliabilityStatus" in body else body.get("reliability_status", "HIGH")),
                    is_glitch_triggered=bool(body.get("isGlitchTriggered") if "isGlitchTriggered" in body else body.get("is_glitch_triggered", False)),
                    topological_diagnostic=str(body.get("topologicalDiagnostic") if "topologicalDiagnostic" in body else body.get("topological_diagnostic", "")),
                    audit_commitment_hash=body.get("auditCommitmentHash") if "auditCommitmentHash" in body else body.get("audit_commitment_hash"),
                    proof_of_necessity=str(body.get("proofOfNecessity") if "proofOfNecessity" in body else body.get("proof_of_necessity", "")),
                    suggested_clarifications=str(body.get("suggestedClarifications") if "suggestedClarifications" in body else body.get("suggested_clarifications", "")),
                    is_synced_to_postgres=True,
                    thread_id=str(body.get("threadId") if "threadId" in body else body.get("thread_id", item.session_id)),
                    thread_title=str(body.get("threadTitle") if "threadTitle" in body else body.get("thread_title", "Hlavní vlákno")),
                    user_name=resolved_user_name,
                )
                await db.merge(msg)
            synced += 1

        await db.commit()
    except HTTPException:
        await db.rollback()
        raise
    except Exception as exc:
        await db.rollback()
        logger.error("Transakce sync_outbox_batch selhala: %s", exc)
        raise HTTPException(status_code=500, detail="Dávková outbox synchronizace selhala.") from exc

    return SyncOutboxBatchResponse(
        status="SUCCESS",
        synced_count=synced,
        deduplicated_count=deduplicated,
        accepted_keys=accepted_keys,
        message=f"Zpracováno {synced} nových outbox položek ({deduplicated} deduplikováno).",
    )


# ==========================================================
# Synchronizace Zpráv (Messages / Records)
# ==========================================================

@sync_router.post("/api/v1/sync/messages", response_model=SyncResponse)
@sync_router.post("/api/sync/records/batch", response_model=SyncResponse)
@sync_router.post("/sync/records/batch", response_model=SyncResponse)
@sync_router.post("/api/v1/sync/records/batch", response_model=SyncResponse)
async def sync_messages_batch(
    payload: SyncMessagesBatchRequest,
    db: AsyncSession = Depends(get_db),
    caller: AuthenticatedCaller = Depends(verify_gateway_auth),
):
    """Příjem dávky zpráv z mobilního klienta a jejich bezpečné uložení do PostgreSQL."""
    from backend.database import set_pg_rls_context

    await set_pg_rls_context(db, caller.uid, "ADMIN_OPERATOR" if caller.is_admin else "STANDARD_USER")
    items = payload.messages or payload.records or []
    synced = 0

    is_user_caller = caller.auth_method == "jwt"
    try:
        for item in items:
            if is_user_caller:
                existing_res = await db.execute(
                    select(OmnisSyncMessage).where(OmnisSyncMessage.id == item.id)
                )
                existing_msg = existing_res.scalar_one_or_none()
                if existing_msg is not None and existing_msg.user_name != caller.uid and not caller.is_admin:
                    raise HTTPException(
                        status_code=status.HTTP_403_FORBIDDEN,
                        detail="Nelze přepsat synchronizovanou zprávu jiného uživatele.",
                    )
            msg = OmnisSyncMessage(
                id=item.id,
                idempotency_key=item.idempotency_key,
                role=item.role,
                content=item.content,
                cognitive_process=item.cognitive_process or "",
                follow_up_questions=item.follow_up_questions or "",
                val_sys=item.val_sys,
                val_econ=item.val_econ,
                val_psych=item.val_psych,
                val_eco=item.val_eco,
                val_law=item.val_law,
                val_sec=item.val_sec,
                val_phys=item.val_phys,
                val_soc=item.val_soc,
                composite_score=item.composite_score,
                domain=item.domain,
                attached_image_path=item.attached_image_path,
                timestamp=item.timestamp,
                defense_tier=item.defense_tier,
                defense_notes=item.defense_notes or "",
                q_omnis_index=item.q_omnis_index,
                quality_tier=item.quality_tier,
                confidence_score=item.confidence_score,
                reliability_status=item.reliability_status,
                is_glitch_triggered=item.is_glitch_triggered,
                topological_diagnostic=item.topological_diagnostic or "",
                audit_commitment_hash=item.audit_commitment_hash,
                proof_of_necessity=item.proof_of_necessity or "",
                suggested_clarifications=item.suggested_clarifications or "",
                is_synced_to_postgres=True,
                thread_id=item.thread_id,
                thread_title=item.thread_title,
                user_name=caller.uid if is_user_caller else item.user_name,
            )
            await db.merge(msg)
            synced += 1

        await db.commit()
    except HTTPException:
        await db.rollback()
        raise
    except Exception as e:
        await db.rollback()
        logger.error("Transakce sync_messages_batch selhala: %s", e)
        raise HTTPException(status_code=500, detail="Dávková synchronizace zpráv selhala.") from e
    return SyncResponse(
        status="SUCCESS",
        synced_count=synced,
        message=f"Úspěšně synchronizováno {synced} zpráv do PostgreSQL (caller={caller.uid}).",
    )


# ==========================================================
# Synchronizace Paměťových Fragmentů (Memory Fragments)
# ==========================================================

@sync_router.post("/api/v1/sync/memory", response_model=SyncResponse)
@sync_router.post("/api/sync/fragments/batch", response_model=SyncResponse)
@sync_router.post("/sync/fragments/batch", response_model=SyncResponse)
@sync_router.post("/api/v1/sync/fragments", response_model=SyncResponse)
async def sync_memory_batch(
    payload: SyncMemoryBatchRequest,
    db: AsyncSession = Depends(get_db),
    caller: AuthenticatedCaller = Depends(verify_gateway_auth),
):
    """Příjem dávky paměťových fragmentů z mobilního klienta a jejich bezpečné uložení do PostgreSQL."""
    from backend.database import set_pg_rls_context

    await set_pg_rls_context(db, caller.uid, "ADMIN_OPERATOR" if caller.is_admin else "STANDARD_USER")
    items = payload.fragments or []
    synced = 0

    is_user_caller = caller.auth_method == "jwt"
    try:
        for item in items:
            if is_user_caller:
                existing_res = await db.execute(
                    select(OmnisSyncMemory).where(OmnisSyncMemory.id == item.id)
                )
                existing_mem = existing_res.scalar_one_or_none()
                if existing_mem is not None and existing_mem.user_name != caller.uid and not caller.is_admin:
                    raise HTTPException(
                        status_code=status.HTTP_403_FORBIDDEN,
                        detail="Nelze přepsat paměťový fragment jiného uživatele.",
                    )
            content_text = item.content or f"{item.title or ''} {item.summary or ''}".strip()
            vec_64 = item.embedding_64 if (item.embedding_64 and len(item.embedding_64) == 64) else None
            mem = OmnisSyncMemory(
                id=item.id,
                idempotency_key=item.idempotency_key,
                content=content_text,
                embedding_64=vec_64,
                domain=item.domain,
                val_sys=item.val_sys,
                val_econ=item.val_econ,
                val_psych=item.val_psych,
                val_eco=item.val_eco,
                val_law=item.val_law,
                val_sec=item.val_sec,
                val_phys=item.val_phys,
                val_soc=item.val_soc,
                importance_score=item.importance_score,
                timestamp=item.timestamp,
                user_name=caller.uid if is_user_caller else item.user_name,
            )
            await db.merge(mem)
            synced += 1

        await db.commit()
    except HTTPException:
        await db.rollback()
        raise
    except Exception as e:
        await db.rollback()
        logger.error("Transakce sync_memory_batch selhala: %s", e)
        raise HTTPException(status_code=500, detail="Synchronizace paměťových fragmentů selhala.") from e
    return SyncResponse(
        status="SUCCESS",
        synced_count=synced,
        message=f"Úspěšně synchronizováno {synced} paměťových fragmentů do PostgreSQL (caller={caller.uid}).",
    )


# ==========================================================
# Synchronizace 8D Telemetrie (Telemetry Logs)
# ==========================================================

@sync_router.post("/api/v1/sync/telemetry", response_model=SyncResponse)
@sync_router.post("/api/sync/telemetry/batch", response_model=SyncResponse)
@sync_router.post("/sync/telemetry/batch", response_model=SyncResponse)
@sync_router.post("/api/v1/sync/telemetry/batch", response_model=SyncResponse)
async def sync_telemetry_batch(
    payload: SyncTelemetryBatchRequest,
    db: AsyncSession = Depends(get_db),
    caller: AuthenticatedCaller = Depends(verify_gateway_auth),
):
    """Příjem telemetrických záznamů a systémových logů z mobilního zařízení."""
    from backend.database import set_pg_rls_context

    await set_pg_rls_context(db, caller.uid, "ADMIN_OPERATOR" if caller.is_admin else "STANDARD_USER")
    items = payload.logs or []
    synced = 0

    try:
        for item in items:
            log_entry = OmnisSyncTelemetry(
                level=item.level,
                tag=item.tag,
                message=item.message,
                metadata_json=item.metadata_json or "{}",
                timestamp=item.timestamp,
            )
            db.add(log_entry)
            synced += 1

        await db.commit()
    except Exception as e:
        await db.rollback()
        logger.error("Transakce sync_telemetry_batch selhala: %s", e)
        raise HTTPException(status_code=500, detail="Synchronizace telemetrie selhala.") from e
    return SyncResponse(
        status="SUCCESS",
        synced_count=synced,
        message=f"Úspěšně synchronizováno {synced} telemetrických záznamů do PostgreSQL (caller={caller.uid}).",
    )
