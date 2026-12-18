from dataclasses import asdict
from datetime import datetime, timezone

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy.ext.asyncio import AsyncSession

from backend.auth_router import get_current_user
from backend.database import get_db, is_mock_session, set_pg_rls_context
from backend.models import User
from backend.gateway import GatekeeperChainException, GatekeeperG1G6
from backend.token_service import token_telemetry_service
from .dev_router import track_token_usage
from .omnis_pipeline import assemble_omnis_cognitive_cycle

router = APIRouter(prefix="/api", tags=["Engine"])


class ProcessQueryRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    query: str = Field(..., min_length=1, max_length=24_000)
    domain: str = Field("SYSTEMS_INTELLIGENCE", min_length=2, max_length=64)


@router.post("/process")
async def process_query(
    payload: ProcessQueryRequest,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
):
    """
    Endpoint pro deterministickou 5-fázovou syntézu dotazu se striktním Pydantic schématem,
    Gatekeeper G1-G6 ochranou a asynchronní DB relací.
    """
    clean_query = payload.query.strip()
    if not clean_query:
        raise HTTPException(status_code=400, detail="Query cannot be empty")

    try:
        gk_in = GatekeeperG1G6.validate_and_sanitize(query=clean_query, strict_tensor_gates=False)
        clean_query = gk_in.sanitized_query or clean_query
    except GatekeeperChainException as exc:
        raise HTTPException(
            status_code=exc.status_code,
            detail={"gate_id": exc.gate_id, "reason": exc.reason, "audit_hash": exc.audit_hash},
        ) from exc

    await set_pg_rls_context(db, str(current_user.id), current_user.role)

    result = await assemble_omnis_cognitive_cycle(
        raw_query=clean_query,
        ontology_domain=payload.domain.strip(),
        gemini_parsed_response=None,
        db=db,
    )

    try:
        GatekeeperG1G6.validate_and_sanitize(
            query=clean_query,
            domain_scores={
                "SYS": result.phase5.sys,
                "ECON": result.phase5.econ,
                "PSYCH": result.phase5.psych,
                "ECO": result.phase5.eco,
                "LAW": result.phase5.law,
                "SEC": result.phase5.sec,
                "PHYS": result.phase5.phys,
                "SOC": result.phase5.soc,
            },
            strict_tensor_gates=True,
        )
    except GatekeeperChainException as exc:
        if exc.gate_id in ("G1", "G2", "G3", "G4"):
            if not is_mock_session(db):
                await db.rollback()
            raise HTTPException(
                status_code=exc.status_code,
                detail={"gate_id": exc.gate_id, "reason": exc.reason, "audit_hash": exc.audit_hash},
            ) from exc

    if not is_mock_session(db):
        try:
            await db.commit()
        except Exception:
            await db.rollback()
            raise

    est = token_telemetry_service.estimate_query_tokens(clean_query)
    prompt_tokens = int(est["estimated_prompt_tokens"])
    completion_tokens = max(1, len(result.formatted_answer) // 4)
    total_tokens = prompt_tokens + completion_tokens
    est_cost_usd = round((total_tokens / 1000.0) * 0.0005, 6)
    usage = {
        "prompt_tokens": prompt_tokens,
        "completion_tokens": completion_tokens,
        "total_tokens": total_tokens,
        "cost_usd": est_cost_usd,
    }
    track_token_usage(usage)

    return {
        "answer": result.formatted_answer,
        "cognitive_process": result.cognitive_process,
        "impact_matrix": result.phase5.model_dump(),
        "consequence_forensics": asdict(result.risk_forensics) if result.risk_forensics else None,
        "follow_up_questions": result.follow_up_questions,
        "token_usage": usage,
        "created_at": datetime.now(timezone.utc).isoformat(),
    }