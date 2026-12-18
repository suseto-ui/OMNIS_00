"""
O.M.N.I.S. Autonomous Knowledge Synthesis & Persistence Module
Handles extraction, storage, and retrieval of successful cognitive fragments (KnowledgeNodes).
Provides async SQLAlchemy operations for FastAPI endpoints and preserves sync wrappers for unit tests.
"""

from __future__ import annotations

import logging
from typing import Any, Dict, List, Optional

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession
from sqlalchemy.orm import Session

from backend.config import is_production_env
from backend.database import DatabaseUnavailableError, is_mock_session
from backend.models import KnowledgeNode

logger = logging.getLogger("omnis.knowledge")


class KnowledgeSynthesisEngine:
    """
    Engine pro autonomní extrakci a syntézu nových znalostních uzlů.
    """

    @classmethod
    async def extract_and_persist_fragment_async(
        cls,
        db: Optional[AsyncSession],
        query: str,
        answer: str,
        matrix: Dict[str, float],
        composite_score: float,
        domain: str,
        *,
        commit: bool = True,
    ) -> Optional[KnowledgeNode]:
        """
        Asynchronní uložení vysoce kvalitního (>0.85) znalostního uzlu do PostgreSQL / SQLAlchemy.
        V ENV=production při absenci živé session selhává fail-closed (DatabaseUnavailableError).
        """
        if composite_score < 0.85:
            return None

        if db is None or is_mock_session(db):
            if is_production_env():
                raise DatabaseUnavailableError(
                    "Database unavailable in production for KnowledgeSynthesisEngine persistence."
                )
            return None

        semantic_core = answer.strip()[:500]
        if not semantic_core:
            return None

        try:
            node = KnowledgeNode(
                domain=domain,
                semantic_core=semantic_core,
                tensor_snapshot=matrix,
                confidence_score=composite_score,
                usage_count=0,
            )
            db.add(node)
            if commit:
                await db.commit()
                await db.refresh(node)
            else:
                await db.flush()
            logger.info("Syntetizován nový znalostní uzel: %s pro doménu %s", node.id, domain)
            return node
        except DatabaseUnavailableError:
            raise
        except Exception as e:
            try:
                await db.rollback()
            except Exception as rb_exc:
                logger.warning("Rollback selhal při chybě syntézy uzlu: %s", rb_exc)
            logger.error("Selhala asynchronní syntéza znalostního uzlu: %s", e)
            return None

    @classmethod
    async def get_relevant_nodes_async(
        cls,
        db: Optional[AsyncSession],
        domain: str,
        limit: int = 5,
    ) -> List[KnowledgeNode]:
        """Asynchronně načte historicky úspěšné znalostní uzly pro danou doménu."""
        if db is None or is_mock_session(db):
            if is_production_env():
                raise DatabaseUnavailableError(
                    "Database unavailable in production for KnowledgeSynthesisEngine retrieval."
                )
            return []

        stmt = (
            select(KnowledgeNode)
            .where(KnowledgeNode.domain == domain)
            .order_by(KnowledgeNode.confidence_score.desc())
            .limit(limit)
        )
        res = await db.execute(stmt)
        return list(res.scalars().all())

    @classmethod
    def extract_and_persist_fragment(
        cls,
        db: Session,
        query: str,
        answer: str,
        matrix: Dict[str, float],
        composite_score: float,
        domain: str,
    ) -> Optional[KnowledgeNode]:
        """Synchronní fallback pro izolované unit testy mimo produkci."""
        if is_production_env():
            raise DatabaseUnavailableError(
                "Synchronous KnowledgeSynthesisEngine persistence is prohibited in production."
            )
        if composite_score < 0.85:
            return None

        semantic_core = answer.strip()[:500]
        if not semantic_core:
            return None

        try:
            node = KnowledgeNode(
                domain=domain,
                semantic_core=semantic_core,
                tensor_snapshot=matrix,
                confidence_score=composite_score,
                usage_count=0,
            )
            db.add(node)
            db.commit()
            if hasattr(db, "refresh"):
                db.refresh(node)
            return node
        except Exception as e:
            db.rollback()
            logger.error("Selhala synchronní syntéza znalostního uzlu: %s", e)
            return None

    @classmethod
    def get_relevant_nodes(cls, db: Session, domain: str, limit: int = 5) -> List[Any]:
        """Synchronní fallback pro izolované unit testy mimo produkci."""
        if is_production_env():
            raise DatabaseUnavailableError(
                "Synchronous KnowledgeSynthesisEngine retrieval is prohibited in production."
            )
        return (
            db.query(KnowledgeNode)
            .filter(KnowledgeNode.domain == domain)
            .order_by(KnowledgeNode.confidence_score.desc())
            .limit(limit)
            .all()
        )
