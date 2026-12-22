"""
O.M.N.I.S. APEX v4.5 - Sovereign Database & Refusal Ladder Engine Layer
Integrates asyncpg, pgvector HNSW 64D queries, Apache AGE CsrKnowledgeGraph,
Retraction Watch Blacklist (Gate G5), and zk_audit_ledger SHA-256 hash chaining.
"""

from __future__ import annotations
import logging
from typing import Any, Dict, Optional
from sqlalchemy import text
from sqlalchemy.ext.asyncio import AsyncSession

logger = logging.getLogger("omnis.db_engine")

async def verify_retraction_watch(db: AsyncSession, query_text: str) -> Optional[Dict[str, Any]]:
    """
    Brána G5: Ověřuje, zda dotaz nebo klíčová slova neodkazují na retrahovaný vědecký výzkum
    v tabulce `retraction_watch_blacklist`.
    """
    if db is None:
        return None
    try:
        sql = text("""
            SELECT doi, title, reason, retraction_date
            FROM public.retraction_watch_blacklist
            WHERE :query ILIKE '%' || title || '%' OR :query ILIKE '%' || COALESCE(doi, '') || '%'
            LIMIT 1;
        """)
        res = await db.execute(sql, {"query": query_text})
        row = res.fetchone()
        if row:
            return {
                "retracted": True,
                "doi": row[0],
                "title": row[1],
                "reason": row[2],
                "date": str(row[3]) if row[3] else "Unknown"
            }
    except Exception as e:
        from backend.config import is_production_env
        if is_production_env():
            logger.error("Retraction watch check failed in production (fail-closed): %s", e)
            raise RuntimeError("Gate G5 retraction watch check unavailable in production.") from e
        logger.debug("Retraction watch check skipped or table missing (non-prod): %s", e)
    return None


async def append_zk_audit_ledger_entry(
    db: AsyncSession,
    *,
    user_id: str,
    query_text: str,
    r_systemic: float,
    tier: str,
    override_active: bool = False,
    payload: Optional[Dict[str, Any]] = None
) -> str:
    """
    Zapíše kryptografický závazek do append-only tabulky `zk_audit_ledger` s SHA-256 řetězením.
    Deleguje na `ZkAuditLedgerService.append_entry` pro 1:1 paritu schématu (PostgreSQL + SQLite).
    """
    if db is None:
        from backend.config import is_production_env
        if is_production_env():
            raise RuntimeError("zk_audit_ledger write requires an active database session in production.")
        return "mock_audit_hash_00000000000000000000000000000000000000000000"

    from backend.security.zk_ledger_service import ZkAuditLedgerService

    record = await ZkAuditLedgerService.append_entry(
        db,
        user_id=user_id,
        query=query_text,
        r_systemic=r_systemic,
        tier=tier,
        override_active=override_active,
        payload=payload,
    )
    return record.commitment_hash
