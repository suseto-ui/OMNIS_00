"""
O.M.N.I.S. v3 Hybrid Sovereign Gateway Router (/api/v3/omnis/process)
Poskytuje přímý proxy endpoint pro Android klienta (OmnisApiService / tryBackendAiProxyResponse),
který deleguje inferenci na serverový LLMCascadeRouter a GeminiKeyPool (cognitive_service).
"""

from __future__ import annotations

import inspect
import logging
import time
from typing import Any, Dict, List, Literal, Optional

from fastapi import APIRouter, Body, Depends, HTTPException, Query, Request, Response, status
from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator
from sqlalchemy.ext.asyncio import AsyncSession

from backend.app.llm_cascade import get_llm_cascade
from backend.auth_router import get_current_user
from backend.database import get_db
from backend.domain_dictionaries import DomainDictionaryEngine
from backend.gateway import GatekeeperChainException, GatekeeperG1G6
from backend.gemini_service import cognitive_service
from backend.models import User
from backend.security import sanitize_prompt
from backend.security.rate_limit_guard import (
    estimate_messages_tokens,
    estimate_tokens,
    get_inference_timeout_seconds,
    normalize_legacy_routing_aliases,
    rate_limiter,
    run_with_timeout,
)
from backend.vault_config_service import get_active_prompt_policy, resolve_execution_preferences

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
    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    user_input: Optional[str] = Field(default=None, min_length=1, max_length=16000)
    domain: Optional[str] = Field(default=None, min_length=2, max_length=64)
    provider_mode: Optional[Literal["groq", "gemini", "openrouter", "all"]] = Field(
        default=None,
    )
    quality_tier: Optional[Literal["eco", "pro"]] = None
    model: Optional[str] = Field(default=None, min_length=2, max_length=128)
    key_slot: Optional[str] = Field(default=None, min_length=2, max_length=80)
    experience_mode: Optional[str] = Field(default="STANDARD", max_length=32)
    eco_mode: Optional[bool] = None

    @model_validator(mode="before")
    @classmethod
    def _normalize_legacy_aliases(cls, raw: Any) -> Any:
        return normalize_legacy_routing_aliases(raw)

    @property
    def mode(self) -> Optional[str]:
        return self.provider_mode

    @field_validator("domain", "model", "key_slot", "experience_mode", mode="before")
    @classmethod
    def _coerce_blank_optional(cls, v: Any) -> Any:
        if v is None:
            return None
        cleaned = str(v).strip()
        return cleaned or None

    @field_validator("provider_mode", "quality_tier", mode="before")
    @classmethod
    def _normalize_routing_literals(cls, v: Any) -> Any:
        if v is None:
            return None
        cleaned = str(v).strip().lower()
        return cleaned or None

    @model_validator(mode="after")
    def _sync_legacy_eco_mode(self) -> "HybridOmnisProcessRequest":
        if self.quality_tier is None and self.eco_mode is not None:
            self.quality_tier = "eco" if self.eco_mode else "pro"
        return self


class HybridOmnisResponse(BaseModel):
    intent: str
    confidence_score: float
    execution_plan: List[HybridExecutionPlanStep] = Field(default_factory=list)
    immediate_response: Optional[str] = None
    required_output_format: str = "PLAIN_TEXT"
    active_persona: Optional[str] = None
    system_entropy: Optional[float] = None
    learned_node_id: Optional[str] = None
    meta: Dict[str, Any] = Field(default_factory=dict)


def _resolve_persona_and_domain(clean_text: str, explicit_domain: Optional[str]) -> tuple[str, str]:
    profile = DomainDictionaryEngine.detect_domain_profile(clean_text)
    persona_obj = profile.get("persona")
    persona_name = getattr(persona_obj, "name", "O.M.N.I.S. Core")
    domain_name = explicit_domain or str(profile.get("name") or "SYSTEMS_INTELLIGENCE")
    return persona_name, domain_name


@omnis_v3_router.post("/process", response_model=HybridOmnisResponse)
async def process_hybrid_omnis_intent(
    request: Request,
    response: Response,
    user_input: Optional[str] = Query(default=None, max_length=16000),
    payload: Optional[HybridOmnisProcessRequest] = Body(default=None),
    _current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> HybridOmnisResponse:
    """
    Sovereign AI Gateway Proxy endpoint pro mobilního klienta O.M.N.I.S.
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
    exp_mode = str((payload.experience_mode if payload and payload.experience_mode else None) or "STANDARD").strip().upper()
    is_expert = exp_mode in ("EXPERT", "PRO", "DEEP")

    if not sanitized.is_safe:
        return HybridOmnisResponse(
            intent="BLOCKED_PROMPT_INJECTION",
            confidence_score=0.20,
            execution_plan=[
                HybridExecutionPlanStep(
                    step_number=1,
                    action_description="Bezpečnostní filtr zachytil nepovolený řídicí vzorec v dotazu.",
                )
            ],
            immediate_response="Tento požadavek nebylo možné zpracovat z bezpečnostních důvodů. Upravte prosím jeho znění.",
            required_output_format="PLAIN_TEXT",
            active_persona=persona_name,
            system_entropy=0.25,
            meta={"blocked": True, "gate_id": "G1"},
        )

    gk_redacted = False
    try:
        # PROČ: /api/v3/omnis/process zpracovává textové dotazy (bez 8D numerických tenzorů);
        # krátký odborný dotaz v EXPERT režimu nesmí být blokován striktní tenzorovou bránou G2.
        gk_res = GatekeeperG1G6.validate_and_sanitize(
            query=clean_input,
            strict_tensor_gates=False,
        )
        clean_input = gk_res.sanitized_query or clean_input
        gk_redacted = bool(getattr(gk_res, "redacted", False))
    except GatekeeperChainException as exc:
        calm_refusal = (
            "Tento požadavek nebylo možné z bezpečnostních důvodů zpracovat. "
            "Upravte prosím jeho znění."
        )
        return HybridOmnisResponse(
            intent=f"REFUSED_{exc.gate_id}",
            confidence_score=0.25,
            execution_plan=[
                HybridExecutionPlanStep(
                    step_number=1,
                    action_description=f"Brána {exc.gate_id}: {exc.reason}",
                )
            ],
            immediate_response=calm_refusal,
            required_output_format="PLAIN_TEXT",
            active_persona=persona_name,
            system_entropy=0.22,
            meta={"blocked": True, "gate_id": exc.gate_id, "gate_reason": exc.reason},
        )

    effective_model, effective_slot = await resolve_execution_preferences(
        user=_current_user,
        requested_model=payload.model if payload else None,
        requested_key_slot=payload.key_slot if payload else None,
        db=db,
    )

    policy_key = "master_system_prompt" if is_expert else "standard_chat_prompt"
    active_policy = await get_active_prompt_policy(policy_key, db)
    sys_prompt_text = str(active_policy.get("content_text") or "").strip()
    if not sys_prompt_text and not is_expert:
        sys_prompt_text = (
            "Jsi užitečný odborný partner. Odpovídej přirozeně, jasně a věcně v jazyce uživatele "
            "bez vypisování systémových stavů, fází nebo interních metrik."
        )

    cascade = get_llm_cascade()
    override_mode = payload.provider_mode if payload else None
    cascade_messages: List[Dict[str, str]] = []
    if sys_prompt_text:
        cascade_messages.append({"role": "system", "content": sys_prompt_text})
    cascade_messages.append({"role": "user", "content": clean_input})

    est_in = estimate_messages_tokens(cascade_messages)
    ticket = await rate_limiter.check_and_reserve(
        request=request,
        user=_current_user,
        estimated_input_tokens=est_in,
        scope="inference",
    )
    response.headers["X-RateLimit-Limit"] = str(ticket.limit)
    response.headers["X-RateLimit-Remaining"] = str(ticket.remaining)

    timeout_s = min(45.0, float(get_inference_timeout_seconds()))
    deadline_monotonic = time.monotonic() + timeout_s

    gen_fn = cascade.generate_completion
    gen_params = inspect.signature(gen_fn).parameters
    gen_kwargs: Dict[str, Any] = {"override_mode": override_mode}
    if "preferred_model" in gen_params or any(p.kind == inspect.Parameter.VAR_KEYWORD for p in gen_params.values()):
        gen_kwargs["preferred_model"] = effective_model
    if "preferred_key_slot" in gen_params or any(p.kind == inspect.Parameter.VAR_KEYWORD for p in gen_params.values()):
        gen_kwargs["preferred_key_slot"] = effective_slot
    if "deadline_monotonic" in gen_params or any(p.kind == inspect.Parameter.VAR_KEYWORD for p in gen_params.values()):
        gen_kwargs["deadline_monotonic"] = deadline_monotonic

    cascade_result = await run_with_timeout(
        gen_fn(cascade_messages, **gen_kwargs),
        timeout_seconds=max(1.0, deadline_monotonic - time.monotonic()),
        operation_name="omnis_v3_process",
    )

    if cascade_result.get("status") == "success" and str(cascade_result.get("content") or "").strip():
        content_text = str(cascade_result["content"]).strip()
        try:
            gk_out = GatekeeperG1G6.validate_and_sanitize(
                query=content_text,
                strict_tensor_gates=False,
            )
            content_text = gk_out.sanitized_query or content_text
            out_redacted = bool(getattr(gk_out, "redacted", False))
        except GatekeeperChainException as exc:
            return HybridOmnisResponse(
                intent=f"REFUSED_OUTPUT_{exc.gate_id}",
                confidence_score=0.25,
                execution_plan=[
                    HybridExecutionPlanStep(
                        step_number=1,
                        action_description=f"Výstupní brána {exc.gate_id}: {exc.reason}",
                    )
                ],
                immediate_response="Vygenerovanou odpověď nebylo možné zobrazit z bezpečnostních důvodů.",
                required_output_format="PLAIN_TEXT",
                active_persona=persona_name,
                system_entropy=0.22,
                meta={"blocked": True, "gate_id": exc.gate_id, "gate_stage": "OUTPUT", "gate_reason": exc.reason},
            )
        provider_label = str(cascade_result.get("model_used") or cascade_result.get("provider") or "Sovereign Cascade")
        await rate_limiter.record_usage_and_audit(
            user=_current_user,
            db=db,
            endpoint="/api/v3/omnis/process",
            model_used=provider_label,
            prompt_tokens=est_in,
            completion_tokens=estimate_tokens(content_text),
        )
        return HybridOmnisResponse(
            intent="HYBRID_CASCADE_SYNTHESIS",
            confidence_score=0.92,
            execution_plan=[
                HybridExecutionPlanStep(
                    step_number=1,
                    action_description=f"Syntéza dokončena přes {provider_label}",
                )
            ],
            immediate_response=content_text,
            required_output_format="MARKDOWN_8D" if is_expert else "PLAIN_TEXT",
            active_persona=persona_name,
            system_entropy=0.08,
            meta={
                "model_used": provider_label,
                "provider": cascade_result.get("provider"),
                "experience_mode": exp_mode,
                "redacted": gk_redacted or out_redacted,
            },
        )

    # Sekundární backendový fallback přes GeminiKeyPool pouze pokud zbývá časový rozpočet
    remaining_after_cascade = deadline_monotonic - time.monotonic()
    if cognitive_service.api_key and remaining_after_cascade > 4.0:
        try:
            answer, _thoughts, _followups, matrix, _forensics, _tokens, _adv, _flags = await run_with_timeout(
                cognitive_service.process_query(
                    query=clean_input,
                    ontology_domain=domain_name,
                    preferred_model=effective_model,
                    preferred_slot=effective_slot,
                    experience_mode=exp_mode,
                    deadline_monotonic=deadline_monotonic,
                ),
                timeout_seconds=remaining_after_cascade,
                operation_name="omnis_v3_gemini_fallback",
            )
            if matrix.composite_score > 0.0 and answer.strip():
                clean_answer = answer.strip()
                try:
                    gk_fb_out = GatekeeperG1G6.validate_and_sanitize(
                        query=clean_answer,
                        strict_tensor_gates=False,
                    )
                    clean_answer = gk_fb_out.sanitized_query or clean_answer
                    fb_out_redacted = bool(getattr(gk_fb_out, "redacted", False))
                except GatekeeperChainException as exc:
                    return HybridOmnisResponse(
                        intent=f"REFUSED_OUTPUT_{exc.gate_id}",
                        confidence_score=0.25,
                        execution_plan=[
                            HybridExecutionPlanStep(
                                step_number=1,
                                action_description=f"Výstupní brána {exc.gate_id}: {exc.reason}",
                            )
                        ],
                        immediate_response="Vygenerovanou odpověď nebylo možné zobrazit z bezpečnostních důvodů.",
                        required_output_format="PLAIN_TEXT",
                        active_persona=persona_name,
                        system_entropy=0.22,
                        meta={"blocked": True, "gate_id": exc.gate_id, "gate_stage": "OUTPUT", "gate_reason": exc.reason},
                    )
                await rate_limiter.record_usage_and_audit(
                    user=_current_user,
                    db=db,
                    endpoint="/api/v3/omnis/process",
                    model_used=effective_model or "gemini_keypool",
                    prompt_tokens=est_in,
                    completion_tokens=estimate_tokens(clean_answer),
                )
                return HybridOmnisResponse(
                    intent="BACKEND_GEMINI_KEYPOOL_SYNTHESIS",
                    confidence_score=round(float(matrix.composite_score), 3),
                    execution_plan=[
                        HybridExecutionPlanStep(
                            step_number=1,
                            action_description="Syntéza dokončena přes serverový GeminiKeyPool",
                        )
                    ],
                    immediate_response=clean_answer,
                    required_output_format="MARKDOWN_8D" if is_expert else "PLAIN_TEXT",
                    active_persona=persona_name,
                    system_entropy=0.09,
                    meta={
                        "model_used": effective_model or "gemini_keypool",
                        "experience_mode": exp_mode,
                        "redacted": gk_redacted or fb_out_redacted,
                    },
                )
        except HTTPException:
            raise
        except Exception as exc:
            logger.warning("Sekundární GeminiKeyPool fallback v /api/v3/omnis/process selhal: %s", exc)

    tiers_tried = cascade_result.get("tiers_tried") or []
    tier_attempts = cascade_result.get("tier_attempts") or []
    open_breakers = cascade_result.get("open_circuit_breakers") or []
    retry_after = int(cascade_result.get("retry_after_seconds") or 0)
    error_code = str(cascade_result.get("error_code") or "PROVIDERS_UNAVAILABLE")
    cascade_state = str(cascade_result.get("cascade_state") or "OPEN")
    if error_code == "RATE_LIMITED":
        http_status = status.HTTP_429_TOO_MANY_REQUESTS
    elif error_code == "DEADLINE_EXCEEDED":
        http_status = status.HTTP_504_GATEWAY_TIMEOUT
    else:
        http_status = status.HTTP_503_SERVICE_UNAVAILABLE
    user_message = str(
        cascade_result.get("user_message")
        or (
            f"Poskytovatelé AI jsou dočasně přetíženi. Zkuste to prosím znovu za {retry_after} s."
            if retry_after > 0
            else "AI služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
        )
    )
    retry_scope = cascade_result.get("retry_scope")
    headers: Dict[str, str] = {}
    if retry_after > 0:
        headers["Retry-After"] = str(retry_after)
    if retry_scope:
        headers["X-Omnis-Retry-Scope"] = str(retry_scope)
    raise HTTPException(
        status_code=http_status,
        headers=headers or None,
        detail={
            "error_code": error_code,
            "user_message": user_message,
            "message": user_message,
            "retry_after_seconds": retry_after,
            "retry_scope": retry_scope,
            "cascade_state": cascade_state,
            "provider_summary": cascade_result.get("provider_summary") or {},
            "tiers_tried": tiers_tried,
            "tier_attempts": tier_attempts,
            "open_circuit_breakers": open_breakers,
            "degraded_mode": True,
        },
    )
