"""
O.M.N.I.S. v3 Hybrid Sovereign Gateway Router (/api/v3/omnis/process)
Poskytuje přímý proxy endpoint pro Android klienta (OmnisApiService / tryBackendAiProxyResponse),
který deleguje inferenci na serverový LLMCascadeRouter a GeminiKeyPool (cognitive_service).
"""

from __future__ import annotations

import logging
from typing import Any, Dict, List, Optional

from fastapi import APIRouter, Body, Depends, HTTPException, Query, status
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from backend.app.llm_cascade import get_llm_cascade
from backend.auth_router import get_current_user
from backend.database import get_db
from backend.domain_dictionaries import DomainDictionaryEngine
from backend.gateway import GatekeeperChainException, GatekeeperG1G6
from backend.gemini_service import cognitive_service
from backend.models import User
from backend.security import sanitize_prompt
from backend.vault_config_service import get_active_prompt_policy

logger = logging.getLogger("omnis.v3_gateway")

omnis_v3_router = APIRouter(prefix="/api/v3/omnis", tags=["OMNIS v3 Hybrid Gateway"])


class HybridToolCallSpec(BaseModel):
    tool_id: str
    parameters: Dict[str, Any] = Field(default_factory=dict)


class HybridExecutionPlanStep(BaseModel):
    step_number: int
    action_description: str
    tool_call: Optional[HybridToolCallSpec] = None


class HybridOmnisProcessRequest(BaseModel):
    user_input: Optional[str] = None
    domain: Optional[str] = None
    mode: Optional[str] = None


class HybridOmnisResponse(BaseModel):
    intent: str
    confidence_score: float
    execution_plan: List[HybridExecutionPlanStep] = Field(default_factory=list)
    immediate_response: Optional[str] = None
    required_output_format: str = "MARKDOWN_8D"
    active_persona: Optional[str] = None
    system_entropy: Optional[float] = None
    learned_node_id: Optional[str] = None


def _resolve_persona_and_domain(clean_text: str, explicit_domain: Optional[str]) -> tuple[str, str]:
    profile = DomainDictionaryEngine.detect_domain_profile(clean_text)
    persona_obj = profile.get("persona")
    persona_name = getattr(persona_obj, "name", "O.M.N.I.S. Core")
    domain_name = explicit_domain or str(profile.get("name") or "SYSTEMS_INTELLIGENCE")
    return persona_name, domain_name


@omnis_v3_router.post("/process", response_model=HybridOmnisResponse)
async def process_hybrid_omnis_intent(
    user_input: Optional[str] = Query(default=None, max_length=16000),
    payload: Optional[HybridOmnisProcessRequest] = Body(default=None),
    _current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> HybridOmnisResponse:
    """
    Sovereign AI Gateway Proxy endpoint pro mobilního klienta O.M.N.I.S.
    Přijímá dotaz v query parametru `user_input` nebo v JSON těle a směruje jej do serverové LLM kaskády.
    """
    raw_input = (payload.user_input if payload and payload.user_input else None) or user_input or ""
    trimmed_input = raw_input.strip()
    if not trimmed_input:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Parametr user_input nesmí být prázdný.",
        )

    sanitized = sanitize_prompt(trimmed_input)
    clean_input = sanitized.sanitized_text or trimmed_input
    persona_name, domain_name = _resolve_persona_and_domain(
        clean_input,
        payload.domain if payload else None,
    )

    if not sanitized.is_safe:
        return HybridOmnisResponse(
            intent="BLOCKED_PROMPT_INJECTION",
            confidence_score=0.20,
            execution_plan=[
                HybridExecutionPlanStep(
                    step_number=1,
                    action_description="Zero-Trust filtr zachytil nepovolený řídicí vektor v dotazu.",
                )
            ],
            immediate_response=(
                "⛔ **VSTUP ZABLOKOVÁN (ZERO-TRUST GATEWAY)**\n\n"
                "Vstupní text obsahuje potenciální manipulační vzorec a byl z bezpečnostních důvodů odmítnut."
            ),
            required_output_format="MARKDOWN_8D",
            active_persona=persona_name,
            system_entropy=0.25,
        )

    try:
        GatekeeperG1G6.validate_and_sanitize(query=clean_input)
    except GatekeeperChainException as exc:
        return HybridOmnisResponse(
            intent=f"REFUSED_{exc.gate_id}",
            confidence_score=0.25,
            execution_plan=[
                HybridExecutionPlanStep(
                    step_number=1,
                    action_description=f"Brána {exc.gate_id} zamítla požadavek: {exc.reason}",
                )
            ],
            immediate_response=f"⛔ **EXPLICIT GROUNDED REFUSAL ({exc.gate_id})**\n\n{exc.reason}",
            required_output_format="MARKDOWN_8D",
            active_persona=persona_name,
            system_entropy=0.22,
        )

    master_policy = await get_active_prompt_policy("master_system_prompt", db)
    master_prompt_text = str(master_policy.get("content_text") or "").strip()

    cascade = get_llm_cascade()
    override_mode = payload.mode if payload else None
    cascade_messages: List[Dict[str, str]] = []
    if master_prompt_text:
        cascade_messages.append({"role": "system", "content": master_prompt_text})
    cascade_messages.append({"role": "user", "content": clean_input})
    cascade_result = await cascade.generate_completion(
        cascade_messages,
        override_mode=override_mode,
    )

    if cascade_result.get("status") == "success" and str(cascade_result.get("content") or "").strip():
        provider_label = str(cascade_result.get("provider") or "Sovereign Cascade")
        return HybridOmnisResponse(
            intent="HYBRID_CASCADE_SYNTHESIS",
            confidence_score=0.92,
            execution_plan=[
                HybridExecutionPlanStep(
                    step_number=1,
                    action_description=f"Syntéza dokončena přes {provider_label}",
                )
            ],
            immediate_response=str(cascade_result["content"]).strip(),
            required_output_format="MARKDOWN_8D",
            active_persona=persona_name,
            system_entropy=0.08,
        )

    # Sekundární backendový fallback přes GeminiKeyPool (pokud jsou v prostředí klíče GEMINI_API_KEY2/3 nebo secrets)
    if cognitive_service.api_key:
        try:
            answer, _thoughts, _followups, matrix, _forensics, _tokens, _adv, _flags = await cognitive_service.process_query(
                query=clean_input,
                ontology_domain=domain_name,
            )
            if matrix.composite_score > 0.0 and answer.strip():
                return HybridOmnisResponse(
                    intent="BACKEND_GEMINI_KEYPOOL_SYNTHESIS",
                    confidence_score=round(float(matrix.composite_score), 3),
                    execution_plan=[
                        HybridExecutionPlanStep(
                            step_number=1,
                            action_description="Syntéza dokončena přes serverový GeminiKeyPool",
                        )
                    ],
                    immediate_response=answer.strip(),
                    required_output_format="MARKDOWN_8D",
                    active_persona=persona_name,
                    system_entropy=0.09,
                )
        except Exception as exc:
            logger.warning("Sekundární GeminiKeyPool fallback v /api/v3/omnis/process selhal: %s", exc)

    tiers_tried = cascade_result.get("tiers_tried") or []
    open_breakers = cascade_result.get("open_circuit_breakers") or []
    detail_msg = (
        "Sovereign Backend je online, ale nemá dostupného žádného LLM poskytovatele "
        f"(vyzkoušené vrstvy: {', '.join(tiers_tried) or 'žádný klíč na serveru'}; "
        f"otevřené jističe: {', '.join(open_breakers) or 'žádné'}). "
        "Nastavte GEMMA4_API_BASE_URL, GROQ_API_KEY, GEMINI_API_KEY nebo OPENROUTER_API_KEY v .env na serveru."
    )
    raise HTTPException(
        status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
        detail={
            "message": detail_msg,
            "tiers_tried": tiers_tried,
            "open_circuit_breakers": open_breakers,
            "degraded_mode": True,
        },
    )
