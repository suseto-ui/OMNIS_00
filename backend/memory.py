import uuid
import logging
from datetime import datetime, timezone
from typing import Any, List, Optional, Union
from fastapi import APIRouter, Depends, HTTPException, Query, status
from pydantic import BaseModel
from sqlalchemy import desc, select
from sqlalchemy.ext.asyncio import AsyncSession

from backend.auth_router import get_current_user
import backend.database as db_module
from backend.database import get_db, project_embedding_to_64d, set_pg_rls_context
from backend.gemini_service import cognitive_service
from backend.models import Conversation, Message, VectorMemory, User
from backend.schemas import ConversationDetail, MemoryItem

logger = logging.getLogger("omnis.api")
memory_router = APIRouter(prefix="/api", tags=["Memory & Conversations"])


def _ensure_uuid_str(raw_id: Any) -> str:
    candidate = str(raw_id or "").strip()
    if not candidate:
        return str(uuid.uuid4())
    try:
        return str(uuid.UUID(candidate))
    except ValueError:
        return str(uuid.uuid5(uuid.NAMESPACE_URL, f"omnis:{candidate}"))


@memory_router.get("/conversations", response_model=List[ConversationDetail])
async def list_conversations(
    limit: int = Query(20, ge=1, le=100),
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> List[ConversationDetail]:
    """Return the most recently updated conversations owned by the caller."""
    await set_pg_rls_context(db, str(current_user.id), current_user.role)
    stmt = select(Conversation)
    if current_user.role != "ADMIN_OPERATOR":
        stmt = stmt.where(Conversation.user_id == str(current_user.id))
    stmt = stmt.order_by(desc(Conversation.updated_at)).limit(limit)
    result = await db.execute(stmt)
    records = result.scalars().all()
    return [ConversationDetail.model_validate(record) for record in records]


async def background_record_vector_memory(
    conversation_id: Optional[Union[uuid.UUID, str]],
    content: str,
    memory_type: str = "semantic",
    metadata_json: Optional[dict] = None,
) -> None:
    """Background task to asynchronously compute embedding and persist L2-normalized 64D vector imprint."""
    try:
        embedding = await cognitive_service.generate_embedding(content)
        embedding_64 = project_embedding_to_64d(embedding)
        if db_module.async_session_factory is None:
            return
        async with db_module.async_session_factory() as session:
            try:
                memory_entry = VectorMemory(
                    conversation_id=str(conversation_id) if conversation_id else None,
                    content=content,
                    embedding=embedding,
                    embedding_64=embedding_64,
                    memory_type=memory_type,
                    metadata_json=metadata_json or {},
                    importance_score=1.0,
                )
                session.add(memory_entry)
                await session.commit()
                logger.info("Background vector memory stored for conversation %s", conversation_id)
            except Exception:
                await session.rollback()
                raise
    except Exception as exc:
        logger.exception("Failed to record background vector memory: %s", exc)


@memory_router.get("/memory", response_model=List[MemoryItem])
async def list_memories(
    limit: int = Query(20, ge=1, le=100),
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> List[MemoryItem]:
    await set_pg_rls_context(db, str(current_user.id), current_user.role)
    stmt = select(VectorMemory)
    if current_user.role != "ADMIN_OPERATOR":
        stmt = stmt.join(
            Conversation, VectorMemory.conversation_id == Conversation.id
        ).where(Conversation.user_id == str(current_user.id))
    stmt = stmt.order_by(desc(VectorMemory.created_at)).limit(limit)
    result = await db.execute(stmt)
    records = result.scalars().all()
    return [MemoryItem.model_validate(r) for r in records]


class SyncThreadsRequest(BaseModel):
    threads: List[dict]


@memory_router.post("/memory/sync")
async def sync_threads(
    payload: SyncThreadsRequest,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
):
    """
    Asynchronní synchronizace konverzačních vláken z lokální databáze do PostgreSQL 17.
    """
    await set_pg_rls_context(db, str(current_user.id), current_user.role)
    synced_count = 0
    try:
        for t in payload.threads:
            t_id = t.get("id")
            if not t_id:
                continue

            conv_id_str = str(t_id)
            ontology_domain = (
                t.get("ontology_domain")
                or t.get("ontologyDomain")
                or "SYSTEMS_INTELLIGENCE"
            )
            thread_title = t.get("title", "Synchronizované Vlákno")

            stmt = select(Conversation).where(Conversation.id == conv_id_str)
            result = await db.execute(stmt)
            existing_conv = result.scalar_one_or_none()

            if not existing_conv:
                new_conv = Conversation(
                    id=conv_id_str,
                    user_id=str(current_user.id),
                    title=thread_title,
                    ontology_domain=ontology_domain,
                    created_at=datetime.now(timezone.utc),
                    updated_at=datetime.now(timezone.utc),
                )
                db.add(new_conv)
                synced_count += 1
            else:
                if existing_conv.user_id != str(current_user.id) and current_user.role != "ADMIN_OPERATOR":
                    raise HTTPException(
                        status_code=status.HTTP_403_FORBIDDEN,
                        detail="Přístup k synchronizaci cizího vlákna byl odepřen.",
                    )
                existing_conv.title = t.get("title", existing_conv.title)
                existing_conv.ontology_domain = (
                    t.get("ontology_domain")
                    or t.get("ontologyDomain")
                    or existing_conv.ontology_domain
                )
                existing_conv.updated_at = datetime.now(timezone.utc)
                db.add(existing_conv)
                thread_title = existing_conv.title

            messages_list = t.get("messages", [])
            for m in messages_list:
                m_id = m.get("id")
                if not m_id:
                    continue
                m_uuid = _ensure_uuid_str(m_id)
                m_stmt = select(Message).where(Message.id == m_uuid)
                m_res = await db.execute(m_stmt)
                existing_msg = m_res.scalar_one_or_none()
                if not existing_msg:
                    thoughts = m.get("cognitive_process") or m.get("cognitive_thoughts") or ""
                    now_dt = datetime.now(timezone.utc)
                    raw_ts = m.get("timestamp_ms") or m.get("timestampMs")
                    ts_ms = int(raw_ts) if raw_ts is not None else int(now_dt.timestamp() * 1000)
                    new_msg = Message(
                        id=m_uuid,
                        conversation_id=conv_id_str,
                        user_id=str(current_user.id),
                        thread_id=conv_id_str,
                        thread_title=thread_title,
                        role=m.get("role", "user"),
                        content=m.get("content") or m.get("text", ""),
                        cognitive_thoughts=thoughts,
                        cognitive_process=thoughts,
                        follow_up_questions=m.get("follow_up_questions") or [],
                        composite_score=float(m.get("composite_score", 0.0) or 0.0),
                        defense_tier=str(m.get("defense_tier", "VERIFIED") or "VERIFIED"),
                        domain=str(m.get("domain") or ontology_domain),
                        idempotency_key=str(m_id),
                        timestamp_ms=ts_ms,
                        created_at=now_dt,
                        updated_at=now_dt,
                    )
                    db.add(new_msg)

        await db.commit()
        return {
            "status": "success",
            "message": f"Úspěšně synchronizováno {synced_count} nově vytvořených vláken z lokální databáze Room.",
            "synced_count": synced_count,
        }
    except HTTPException:
        await db.rollback()
        raise
    except Exception as exc:
        await db.rollback()
        logger.error("Chyba při asynchronní synchronizaci z lokální databáze Room: %s", exc)
        from backend.config import is_production_env
        if is_production_env():
            raise HTTPException(
                status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
                detail="Synchronizace vláken do PostgreSQL selhala.",
            ) from exc
        return {
            "status": "partial_success",
            "message": "Chyba synchronizace (uloženo lokálně).",
            "synced_count": 0,
        }
