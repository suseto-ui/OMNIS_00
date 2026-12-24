from dataclasses import asdict
from datetime import datetime, timezone
from typing import Any, Dict, Optional

from fastapi import APIRouter, Depends, HTTPException, Request, Response
from pydantic import BaseModel, ConfigDict, Field, field_validator
from sqlalchemy.ext.asyncio import AsyncSession

from backend.auth_router import get_current_user
from backend.database import get_db, is_mock_session, set_pg_rls_context
from backend.gateway import GatekeeperChainException, GatekeeperG1G6
from backend.models import User
from backend.security.rate_limit_guard import (
    check_and_consume_persistent_quota,
    estimate_tokens,
    rate_limiter,
)
from backend.token_service import token_telemetry_service

from .dev import track_token_usage
from .omnis_pipeline import (
    ORTHOGONAL_8D_DEFINITIONS,
    PERCOLATION_THRESHOLD_PC,
    PROMPT_POLICY_8D_V46_KEY,
    W_MIN_DOMAIN_WEIGHT,
    assemble_omnis_cognitive_cycle,
    validate_domain_weights_strict,
)

router = APIRouter(prefix="/api", tags=["Engine"])


class ProcessQueryRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    query: str = Field(..., min_length=1, max_length=24_000)
    domain: str = Field("SYSTEMS_INTELLIGENCE", min_length=2, max_length=64)
    domain_weights: Optional[Dict[str, float]] = None

    @field_validator("domain_weights", mode="before")
    @classmethod
    def _validate_domain_weights(cls, v: Any) -> Any:
        if v is None:
            return None
        return validate_domain_weights_strict(v)


@router.post("/process")
async def process_query(
    request: Request,
    response: Response,
    payload: ProcessQueryRequest,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
):
    """
    Endpoint pro deterministickou 5-fázovou syntézu dotazu se striktním Pydantic schématem,
    autentizací, rate_limit_guard kvótou, Gatekeeper G1-G6 ochranou, váženou 8D rovinou
    a asynchronní DB relací.
    """
    clean_query = payload.query.strip()
    if not clean_query:
        raise HTTPException(status_code=400, detail="Query cannot be empty")

    try:
        gk_in = GatekeeperG1G6.validate_and_sanitize(
            query=clean_query,
            strict_tensor_gates=False,
            domain_weights=payload.domain_weights,
        )
        clean_query = gk_in.sanitized_query or clean_query
    except GatekeeperChainException as exc:
        raise HTTPException(
            status_code=exc.status_code,
            detail={"gate_id": exc.gate_id, "reason": exc.reason, "audit_hash": exc.audit_hash},
        ) from exc

    est = token_telemetry_service.estimate_query_tokens(clean_query)
    prompt_tokens = int(est["estimated_prompt_tokens"])

    ticket = await rate_limiter.check_and_reserve(
        request=request,
        user=current_user,
        estimated_input_tokens=prompt_tokens,
        scope="inference",
        db=db,
    )
    persistent_headers: dict[str, str] = {}
    if not is_mock_session(db):
        persistent_res = await check_and_consume_persistent_quota(
            db,
            user_id=str(current_user.id),
            role=current_user.role,
            estimated_tokens=prompt_tokens,
        )
        persistent_headers = dict(persistent_res.get("headers") or {})

    response.headers["X-RateLimit-Limit"] = persistent_headers.get("X-RateLimit-Limit", str(ticket.limit))
    response.headers["X-RateLimit-Remaining"] = persistent_headers.get("X-RateLimit-Remaining", str(ticket.remaining))
    if "Retry-After" in persistent_headers:
        response.headers["Retry-After"] = persistent_headers["Retry-After"]

    await set_pg_rls_context(db, str(current_user.id), current_user.role)

    result = await assemble_omnis_cognitive_cycle(
        raw_query=clean_query,
        ontology_domain=payload.domain.strip(),
        gemini_parsed_response=None,
        db=db,
        domain_weights=gk_in.sanitized_domain_weights,
    )

    try:
        gk_out = GatekeeperG1G6.validate_and_sanitize(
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
            domain_weights=result.phase5.dimension_weights,
            strict_tensor_gates=True,
        )
    except GatekeeperChainException as exc:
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

    completion_tokens = max(1, estimate_tokens(result.formatted_answer))
    total_tokens = prompt_tokens + completion_tokens
    est_cost_usd = round((total_tokens / 1000.0) * 0.0005, 6)
    usage = {
        "prompt_tokens": prompt_tokens,
        "completion_tokens": completion_tokens,
        "total_tokens": total_tokens,
        "cost_usd": est_cost_usd,
    }
    track_token_usage(usage)
    await rate_limiter.record_usage_and_audit(
        user=current_user,
        db=db,
        endpoint="/api/process",
        model_used="omnis_deterministic_5phase",
        prompt_tokens=prompt_tokens,
        completion_tokens=completion_tokens,
    )

    impact_matrix = result.phase5.model_dump()

    return {
        "answer": result.formatted_answer,
        "cognitive_process": result.cognitive_process,
        "impact_matrix": impact_matrix,
        "deep_dive_axes": impact_matrix.get("deep_dive_axes", []),
        "marginal_axes": result.phase2.marginal_axes,
        "dimension_weights": gk_out.sanitized_domain_weights,
        "shannon_entropy": gk_out.shannon_entropy,
        "entropy_status": gk_out.entropy_status,
        "w_min": W_MIN_DOMAIN_WEIGHT,
        "percolation_threshold_pc": PERCOLATION_THRESHOLD_PC,
        "prompt_policy_key": PROMPT_POLICY_8D_V46_KEY,
        "orthogonal_definitions": ORTHOGONAL_8D_DEFINITIONS,
        "consequence_forensics": asdict(result.risk_forensics) if result.risk_forensics else None,
        "follow_up_questions": result.follow_up_questions,
        "token_usage": usage,
        "created_at": datetime.now(timezone.utc).isoformat(),
    }
