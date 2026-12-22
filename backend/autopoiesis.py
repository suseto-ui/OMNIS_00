from fastapi import APIRouter, BackgroundTasks, Depends, HTTPException
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from backend.auth_router import get_current_user
from backend.database import get_db, set_pg_rls_context
from backend.models import Conversation, Message, ImpactMatrixMetric, User
from backend.schemas import AutopoieticFeedbackRequest, AutopoieticFeedbackResponse
from backend.memory import background_record_vector_memory

autopoiesis_router = APIRouter(prefix="/api", tags=["Autopoiesis"])

@autopoiesis_router.get("/autopoiesis/status")
async def get_autopoietic_status(
    _current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
):
    """Vrací globální stav a telemetrii autopoietické adaptivní smyčky."""
    from sqlalchemy import func
    from backend.config import is_production_env
    from backend.database import DatabaseUnavailableError, is_mock_session

    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Database unavailable in production for autopoietic status.")
        tracked_metrics = 0
        avg_composite = None
    else:
        stmt = select(
            func.count(ImpactMatrixMetric.id),
            func.avg(ImpactMatrixMetric.composite_score),
        )
        row = (await db.execute(stmt)).one()
        tracked_metrics = int(row[0] or 0)
        avg_composite = round(float(row[1]), 4) if row[1] is not None else None

    adaptation_stats = {
        "status": "active",
        "homeostasis_target": 0.95,
        "current_adaptation_level": "DYNAMIC_RECALIBRATION",
        "tracked_metrics_count": tracked_metrics,
        "average_composite_score": avg_composite,
        "calibration_weights": {
            "SYS": 1.0, "ECON": 1.0, "PSYCH": 1.0, "ECO": 1.0,
            "LAW": 1.0, "SEC": 1.0, "PHYS": 1.0, "SOC": 1.0
        },
        "description": "Autopoietická smyčka monitoruje uživatelskou valenci a upravuje sémantické vyhledávání v reálném čase."
    }
    return adaptation_stats

@autopoiesis_router.post("/feedback", response_model=AutopoieticFeedbackResponse)
async def submit_feedback(
    payload: AutopoieticFeedbackRequest,
    background_tasks: BackgroundTasks,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> AutopoieticFeedbackResponse:
    import logging
    from backend.config import is_production_env
    from backend.database import DatabaseUnavailableError, is_mock_session

    logger = logging.getLogger("omnis.autopoiesis")
    adaptation_delta = (payload.user_rating - 3) * 0.05

    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Database unavailable in production for autopoietic feedback.")
    else:
        try:
            await set_pg_rls_context(db, str(current_user.id), current_user.role)
            message = await db.get(Message, payload.message_id)
            if message:
                conv = await db.get(Conversation, message.conversation_id)
                if conv and conv.user_id != str(current_user.id) and current_user.role != "ADMIN_OPERATOR":
                    raise HTTPException(status_code=403, detail="Přístup ke zprávě odepřen.")
            if message and payload.adjusted_matrix:
                stmt = select(ImpactMatrixMetric).where(ImpactMatrixMetric.message_id == message.id)
                result = await db.execute(stmt)
                metric = result.scalar_one_or_none()
                if metric:
                    metric.sys = payload.adjusted_matrix.sys
                    metric.econ = payload.adjusted_matrix.econ
                    metric.psych = payload.adjusted_matrix.psych
                    metric.eco = payload.adjusted_matrix.eco
                    metric.law = payload.adjusted_matrix.law
                    metric.sec = payload.adjusted_matrix.sec
                    metric.phys = payload.adjusted_matrix.phys
                    metric.soc = payload.adjusted_matrix.soc
                    metric.composite_score = payload.adjusted_matrix.composite_score
                    metric.reasoning = payload.adjusted_matrix.reasoning
                    await db.commit()
        except HTTPException:
            await db.rollback()
            raise
        except DatabaseUnavailableError:
            await db.rollback()
            raise
        except Exception as exc:
            await db.rollback()
            logger.error("Failed to persist autopoietic feedback: %s", exc)
            raise HTTPException(status_code=500, detail="Uložení autopoietické zpětné vazby selhalo.") from exc

    fb_text = payload.feedback_text or f"Hodnocení valence: {payload.user_rating}/5"

    background_tasks.add_task(
        background_record_vector_memory,
        conversation_id=payload.conversation_id,
        content=f"[Autopoietická zpětná vazba]: {fb_text}",
        memory_type="autopoietic_feedback",
        metadata_json={"user_rating": payload.user_rating, "delta": adaptation_delta},
    )

    return AutopoieticFeedbackResponse(
        status="success",
        adaptation_delta=round(adaptation_delta, 3),
        message="Autopoietická smyčka byla aktualizována novým otiskem.",
    )
