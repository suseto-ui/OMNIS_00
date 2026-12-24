"""
O.M.N.I.S. Remote Config, AI Inference Proxy & Admin Secret Vault Router
"""

from __future__ import annotations

import inspect
import logging
import time
from typing import Any, Dict, List, Literal, Optional

from fastapi import APIRouter, Depends, HTTPException, Request, Response, status
from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator
from sqlalchemy.ext.asyncio import AsyncSession

from backend.admin_router import get_current_admin
from backend.app.llm_cascade import get_llm_cascade
from backend.auth_router import get_current_user
from backend.database import get_db
from backend.gemini_service import cognitive_service
from backend.models import User
from backend.omnis_pipeline import parse_llm_json_or_text
from backend.security import sanitize_prompt
from backend.security.rate_limit_guard import (
    ALLOWED_DOCUMENT_MIMES,
    ALLOWED_VISION_MIMES,
    estimate_tokens,
    get_inference_timeout_seconds,
    normalize_legacy_routing_aliases,
    rate_limiter,
    run_with_timeout,
    sanitize_filename,
    validate_and_decode_base64_payload,
)
from backend.vault_config_service import (
    build_bootstrap_payload,
    build_client_gate_payload,
    build_vault_snapshot,
    delete_vault_key,
    get_active_prompt_policy,
    get_admin_execution_config,
    get_all_runtime_flags_admin,
    list_models_admin,
    list_prompt_policies_admin,
    list_vault_keys_masked,
    resolve_execution_preferences,
    sync_vault_key_telemetry,
    test_vault_key_connection,
    update_runtime_config_section,
    update_user_preferences,
    update_vault_key_meta,
    update_vault_sequence_control,
    upsert_model_entry,
    upsert_prompt_policy,
    upsert_vault_key,
    verify_model_registry_live,
)

logger = logging.getLogger("omnis.remote_config")

remote_config_router = APIRouter(prefix="/api/v1", tags=["Remote Config & AI Proxy"])


# ==========================================================
# Pydantic Schemas
# ==========================================================

class UserPreferencesPatch(BaseModel):
    language: Optional[str] = None
    eco_mode: Optional[bool] = None
    preferred_model: Optional[str] = None
    experience_mode: Optional[str] = None
    priority_profile: Optional[str] = None
    custom_domain_weights: Optional[Dict[str, float]] = None
    saved_presets: Optional[List[Dict[str, Any]]] = None
    tts_enabled: Optional[bool] = None


def _coerce_blank_str(v: Any) -> Any:
    if v is None:
        return None
    cleaned = str(v).strip()
    return cleaned or None


def _normalize_mime_before(v: Any) -> Any:
    if v is None:
        return v
    return str(v).split(";", 1)[0].strip().lower()


class VisionOcrRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    image_base64: str = Field(..., min_length=8, max_length=22_000_000)
    mime_type: Literal["image/jpeg", "image/jpg", "image/png", "image/webp", "image/gif"] = Field(default="image/jpeg")
    mode: Literal["general", "legal_audit"] = Field(default="general")
    model: Optional[str] = Field(default=None, min_length=2, max_length=128)
    key_slot: Optional[str] = Field(default=None, min_length=2, max_length=80)

    @field_validator("model", "key_slot", mode="before")
    @classmethod
    def _clean_opt(cls, v: Any) -> Any:
        return _coerce_blank_str(v)

    @field_validator("mime_type", mode="before")
    @classmethod
    def _clean_mime(cls, v: Any) -> Any:
        return _normalize_mime_before(v)


class DocumentExtractRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    data_base64: str = Field(..., min_length=8, max_length=22_000_000)
    mime_type: Literal[
        "application/pdf",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "text/plain",
    ] = Field(default="application/pdf")
    filename: Optional[str] = Field(default=None, max_length=180)
    model: Optional[str] = Field(default=None, min_length=2, max_length=128)
    key_slot: Optional[str] = Field(default=None, min_length=2, max_length=80)

    @field_validator("model", "key_slot", "filename", mode="before")
    @classmethod
    def _clean_opt(cls, v: Any) -> Any:
        return _coerce_blank_str(v)

    @field_validator("mime_type", mode="before")
    @classmethod
    def _clean_mime(cls, v: Any) -> Any:
        return _normalize_mime_before(v)


class DialecticRequest(BaseModel):
    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    thesis: str = Field(..., min_length=2, max_length=12000)
    domain: str = Field(default="SYSTEMS_INTELLIGENCE", min_length=2, max_length=64)
    provider_mode: Optional[Literal["groq", "gemini", "openrouter", "all"]] = Field(
        default=None,
    )
    quality_tier: Optional[Literal["eco", "pro"]] = None
    model: Optional[str] = Field(default=None, min_length=2, max_length=128)
    key_slot: Optional[str] = Field(default=None, min_length=2, max_length=80)

    @model_validator(mode="before")
    @classmethod
    def _normalize_legacy_aliases(cls, raw: Any) -> Any:
        return normalize_legacy_routing_aliases(raw)

    @property
    def mode(self) -> Optional[str]:
        return self.provider_mode

    @field_validator("model", "key_slot", mode="before")
    @classmethod
    def _clean_opt(cls, v: Any) -> Any:
        return _coerce_blank_str(v)

    @field_validator("provider_mode", "quality_tier", mode="before")
    @classmethod
    def _normalize_routing(cls, v: Any) -> Any:
        cleaned = _coerce_blank_str(v)
        return cleaned.lower() if isinstance(cleaned, str) else cleaned


class ComparisonRecordSpec(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: str = Field(default="", max_length=128)
    title: str = Field(default="", max_length=256)
    content: str = Field(default="", max_length=16000)
    domain: str = Field(default="SYSTEMS_INTELLIGENCE", max_length=64)
    composite_score: float = Field(default=0.5, ge=0.0, le=1.0)


class CompareRecordsRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    records: List[ComparisonRecordSpec] = Field(..., min_length=2, max_length=12)
    model: Optional[str] = Field(default=None, min_length=2, max_length=128)
    key_slot: Optional[str] = Field(default=None, min_length=2, max_length=80)

    @field_validator("model", "key_slot", mode="before")
    @classmethod
    def _clean_opt(cls, v: Any) -> Any:
        return _coerce_blank_str(v)


class SummarizeThreadRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    records: List[str] = Field(..., min_length=1, max_length=200)
    thread_title: Optional[str] = Field(default=None, max_length=200)
    model: Optional[str] = Field(default=None, min_length=2, max_length=128)
    key_slot: Optional[str] = Field(default=None, min_length=2, max_length=80)

    @field_validator("model", "key_slot", "thread_title", mode="before")
    @classmethod
    def _clean_opt(cls, v: Any) -> Any:
        return _coerce_blank_str(v)


class VaultKeyUpsertRequest(BaseModel):
    slot_name: str = Field(..., min_length=2, max_length=80)
    provider: str = Field(..., min_length=2, max_length=40)
    raw_value: str = Field(..., min_length=6, max_length=512)
    priority: int = Field(default=100, ge=1, le=9999)
    is_active: bool = Field(default=True)
    endpoint_url: Optional[str] = Field(default=None, max_length=512)

    @field_validator("endpoint_url", mode="before")
    @classmethod
    def _clean_endpoint(cls, v: Any) -> Any:
        return _coerce_blank_str(v)


class VaultKeyMetaPatch(BaseModel):
    is_active: Optional[bool] = None
    priority: Optional[int] = Field(default=None, ge=1, le=9999)


class VaultSequenceUpdateRequest(BaseModel):
    action: Literal["SET_SLOT", "NEXT", "SET_MODE", "SET_EXECUTION_CONFIG", "RESET_STATUSES"] = Field(
        default="SET_EXECUTION_CONFIG"
    )
    slot_name: Optional[str] = Field(default=None, max_length=80)
    mode: Optional[Literal["AUTO", "MANUAL"]] = None
    execution_model: Optional[str] = Field(default=None, max_length=128)
    allow_failover: Optional[bool] = None


class ModelRegistryUpsertRequest(BaseModel):
    model_id: str = Field(..., min_length=2, max_length=128)
    provider: str = Field(default="gemini")
    display_name: str = Field(..., min_length=2, max_length=128)
    tier: str = Field(default="eco")
    capabilities: List[str] = Field(default_factory=lambda: ["text"])
    allowed_roles: List[str] = Field(default_factory=lambda: ["STANDARD_USER", "AUDITOR", "ADMIN_OPERATOR"])
    priority: int = Field(default=100, ge=1, le=9999)
    max_tokens: int = Field(default=4096, ge=256, le=131072)
    is_enabled: bool = Field(default=True)
    is_default_eco: bool = Field(default=False)
    is_default_pro: bool = Field(default=False)


class PromptPolicyPatchRequest(BaseModel):
    category: Optional[str] = None
    title: Optional[str] = None
    content_text: Optional[str] = None
    config_json: Optional[Dict[str, Any]] = None
    is_active: Optional[bool] = None
    min_role: Optional[str] = None


class RuntimeFlagsUpdateRequest(BaseModel):
    section: str = Field(default="feature_flags")
    values: Dict[str, Any] = Field(default_factory=dict)


# ==========================================================
# Public Pre-Auth Gate & Authenticated Bootstrap
# ==========================================================

@remote_config_router.get("/client-gate")
async def get_client_gate(db: AsyncSession = Depends(get_db)) -> Dict[str, Any]:
    """Veřejný pre-auth endpoint vracející minimální podporovanou verzi APK, stav údržby a krátký úvod."""
    return await build_client_gate_payload(db)


@remote_config_router.get("/config/bootstrap")
async def get_config_bootstrap(
    response: Response,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    """Vrátí dynamickou konfiguraci, modely, flagy, kvóty a preference po přihlášení."""
    payload = await build_bootstrap_payload(current_user, db)
    response.headers["X-Config-Version"] = str(payload.get("config_version", 1))
    return payload


@remote_config_router.put("/user/preferences")
async def put_user_preferences(
    patch: UserPreferencesPatch,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    """Uloží uživatelské preference, presety a váhy 8D domén na server."""
    updated = await update_user_preferences(current_user, patch.model_dump(exclude_none=True), db)
    return {"status": "success", "preferences": updated}


# ==========================================================
# Authenticated Unified AI Inference Proxy Endpoints
# (Zero-Secret APK — veškeré API klíče zůstávají v serverovém trezoru)
# ==========================================================

def _extract_json_block(text: str) -> Optional[Dict[str, Any]]:
    parsed, _plain = parse_llm_json_or_text(text)
    return parsed


def _invoke_cascade_safe(
    cascade: Any,
    messages: List[Dict[str, str]],
    *,
    override_mode: Optional[str] = None,
    preferred_model: Optional[str] = None,
    preferred_key_slot: Optional[str] = None,
    deadline_monotonic: Optional[float] = None,
):
    fn = cascade.generate_completion
    try:
        params = inspect.signature(fn).parameters
        kwargs: Dict[str, Any] = {"override_mode": override_mode}
        if "preferred_model" in params or any(p.kind == inspect.Parameter.VAR_KEYWORD for p in params.values()):
            kwargs["preferred_model"] = preferred_model
        if "preferred_key_slot" in params or any(p.kind == inspect.Parameter.VAR_KEYWORD for p in params.values()):
            kwargs["preferred_key_slot"] = preferred_key_slot
        if "deadline_monotonic" in params or any(p.kind == inspect.Parameter.VAR_KEYWORD for p in params.values()):
            kwargs["deadline_monotonic"] = deadline_monotonic
        return fn(messages, **kwargs)
    except Exception:
        return fn(messages, override_mode=override_mode)


def _invoke_generate_raw_safe(**kwargs: Any):
    fn = cognitive_service.generate_raw_text
    try:
        params = inspect.signature(fn).parameters
        if "deadline_monotonic" not in params and not any(p.kind == inspect.Parameter.VAR_KEYWORD for p in params.values()):
            kwargs.pop("deadline_monotonic", None)
    except Exception:
        kwargs.pop("deadline_monotonic", None)
    return fn(**kwargs)


async def _sync_cascade_telemetry(db: Optional[AsyncSession], cascade_res: Optional[Dict[str, Any]]) -> None:
    if db is None or not isinstance(cascade_res, dict):
        return
    attempts = cascade_res.get("tier_attempts")
    if not isinstance(attempts, list):
        return
    for item in attempts:
        if not isinstance(item, dict):
            continue
        slot_alias = str(item.get("slot_alias") or "").strip()
        if not slot_alias:
            continue
        http_status = item.get("http_status")
        err_code = item.get("error_code")
        if err_code in ("CIRCUIT_OPEN", "MODEL_CIRCUIT_OPEN", "MODEL_SKIPPED"):
            continue
        ok = http_status == 200 and not err_code
        await sync_vault_key_telemetry(
            db,
            slot_name=slot_alias,
            success=ok,
            http_status=http_status,
            error_detail=item.get("error_detail"),
        )


def _raise_providers_unavailable(
    *,
    last_cascade_res: Optional[Dict[str, Any]] = None,
    err_detail: Optional[str] = None,
    local_quota: Optional[Dict[str, Any]] = None,
) -> None:
    retry_after = int((last_cascade_res or {}).get("retry_after_seconds") or 0)
    error_code = str((last_cascade_res or {}).get("error_code") or "PROVIDERS_UNAVAILABLE")
    if error_code == "RATE_LIMITED":
        http_status = status.HTTP_429_TOO_MANY_REQUESTS
    elif error_code == "DEADLINE_EXCEEDED":
        http_status = status.HTTP_504_GATEWAY_TIMEOUT
    else:
        http_status = status.HTTP_503_SERVICE_UNAVAILABLE
    user_msg = str(
        (last_cascade_res or {}).get("user_message")
        or (
            f"Poskytovatelé AI jsou dočasně přetíženi. Zkuste to prosím znovu za {retry_after} s."
            if retry_after > 0
            else "AI služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
        )
    )
    cascade_state = str((last_cascade_res or {}).get("cascade_state") or "OPEN")
    tier_attempts = (last_cascade_res or {}).get("tier_attempts") or []
    retry_scope = (last_cascade_res or {}).get("retry_scope")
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
            "user_message": user_msg,
            "message": user_msg,
            "retry_after_seconds": retry_after,
            "retry_scope": retry_scope,
            "cascade_state": cascade_state,
            "tier_attempts": tier_attempts,
            "provider_summary": (last_cascade_res or {}).get("provider_summary") or (
                {"detail": err_detail[:180]} if err_detail else {}
            ),
            "local_quota": local_quota,
            "degraded_mode": True,
        },
    )


def _gemini_model_candidates(effective_model: Optional[str]) -> Optional[List[str]]:
    if effective_model and effective_model.startswith("gemini"):
        raw_candidates = [
            effective_model,
            "gemini-3.8-flash",
            "gemini-3.5-flash-lite",
        ]
        deduped = list(dict.fromkeys(raw_candidates))
        unavailable = getattr(get_llm_cascade(), "unavailable_models", set()) or set()
        available = [m for m in deduped if f"gemini:{m}" not in unavailable]
        return available or deduped
    return None


@remote_config_router.post("/inference/vision-ocr")
async def proxy_vision_ocr(
    req: VisionOcrRequest,
    request: Request,
    response: Response,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    effective_model, effective_slot = await resolve_execution_preferences(
        user=current_user,
        requested_model=req.model,
        requested_key_slot=req.key_slot,
        db=db,
    )
    clean_b64, decoded_bytes, normalized_mime = validate_and_decode_base64_payload(
        req.image_base64,
        req.mime_type,
        ALLOWED_VISION_MIMES,
    )
    est_in = 512 + min(4096, len(decoded_bytes) // 256)
    ticket = await rate_limiter.check_and_reserve(
        request=request,
        user=current_user,
        estimated_input_tokens=est_in,
        scope="inference",
    )
    response.headers["X-RateLimit-Limit"] = str(ticket.limit)
    response.headers["X-RateLimit-Remaining"] = str(ticket.remaining)

    policy = await get_active_prompt_policy("vision_ocr_prompt", db)
    legal_policy = await get_active_prompt_policy("legal_ocr_rules", db)
    sys_prompt = str(policy.get("content_text") or "Extrahuj přesně viditelný text a strukturu obrazu.")
    if req.mode == "legal_audit":
        keywords = ", ".join((legal_policy.get("config_json") or {}).get("flag_keywords") or [])
        sys_prompt += f"\nProveď i kontrolu rizikových ujednání (klíčové indikátory: {keywords})."

    timeout_s = min(45.0, float(get_inference_timeout_seconds()))
    deadline = time.monotonic() + timeout_s
    text, model_used, err = await run_with_timeout(
        _invoke_generate_raw_safe(
            prompt="Analyzuj přiložený obraz a vrať přesný přepis i zjištěné struktury.",
            system_instruction=sys_prompt,
            models=_gemini_model_candidates(effective_model),
            temperature=0.1,
            inline_data_b64=clean_b64,
            inline_mime=normalized_mime,
            preferred_slot=effective_slot,
            deadline_monotonic=deadline,
        ),
        timeout_seconds=max(1.0, deadline - time.monotonic()),
        operation_name="vision_ocr",
    )
    local_quota = rate_limiter.local_quota_snapshot(current_user)
    if not text:
        _raise_providers_unavailable(err_detail=err, local_quota=local_quota)
    await rate_limiter.record_usage_and_audit(
        user=current_user,
        db=db,
        endpoint="/api/v1/inference/vision-ocr",
        model_used=model_used or "gemini-vision-server",
        prompt_tokens=est_in,
        completion_tokens=estimate_tokens(text),
    )
    return {
        "status": "success",
        "text": text,
        "model_used": model_used or "gemini-vision-server",
        "mode": req.mode,
        "local_quota": local_quota,
    }


@remote_config_router.post("/inference/document-extract")
async def proxy_document_extract(
    req: DocumentExtractRequest,
    request: Request,
    response: Response,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    effective_model, effective_slot = await resolve_execution_preferences(
        user=current_user,
        requested_model=req.model,
        requested_key_slot=req.key_slot,
        db=db,
    )
    clean_b64, decoded_bytes, normalized_mime = validate_and_decode_base64_payload(
        req.data_base64,
        req.mime_type,
        ALLOWED_DOCUMENT_MIMES,
    )
    est_in = 512 + min(8192, len(decoded_bytes) // 128)
    ticket = await rate_limiter.check_and_reserve(
        request=request,
        user=current_user,
        estimated_input_tokens=est_in,
        scope="inference",
    )
    response.headers["X-RateLimit-Limit"] = str(ticket.limit)
    response.headers["X-RateLimit-Remaining"] = str(ticket.remaining)

    policy = await get_active_prompt_policy("document_extract_prompt", db)
    sys_prompt = str(policy.get("content_text") or "Extrahuj čistý strukturovaný text dokumentu.")
    doc_label = sanitize_filename(req.filename)

    timeout_s = min(45.0, float(get_inference_timeout_seconds()))
    deadline = time.monotonic() + timeout_s
    text, model_used, err = await run_with_timeout(
        _invoke_generate_raw_safe(
            prompt=f"Extrahuj veškerý text a klíčové sekce z přiloženého souboru '{doc_label}'.",
            system_instruction=sys_prompt,
            models=_gemini_model_candidates(effective_model),
            temperature=0.1,
            inline_data_b64=clean_b64,
            inline_mime=normalized_mime,
            preferred_slot=effective_slot,
            deadline_monotonic=deadline,
        ),
        timeout_seconds=max(1.0, deadline - time.monotonic()),
        operation_name="document_extract",
    )
    local_quota = rate_limiter.local_quota_snapshot(current_user)
    if not text:
        _raise_providers_unavailable(err_detail=err, local_quota=local_quota)
    await rate_limiter.record_usage_and_audit(
        user=current_user,
        db=db,
        endpoint="/api/v1/inference/document-extract",
        model_used=model_used or "gemini-document-server",
        prompt_tokens=est_in,
        completion_tokens=estimate_tokens(text),
    )
    return {
        "status": "success",
        "text": text,
        "model_used": model_used or "gemini-document-server",
        "filename": doc_label,
        "local_quota": local_quota,
    }


@remote_config_router.post("/inference/dialectic")
async def proxy_dialectic_debate(
    req: DialecticRequest,
    request: Request,
    response: Response,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    effective_model, effective_slot = await resolve_execution_preferences(
        user=current_user,
        requested_model=req.model,
        requested_key_slot=req.key_slot,
        db=db,
    )
    sanitized = sanitize_prompt(req.thesis)
    if not sanitized.is_safe:
        raise HTTPException(status_code=400, detail="Teze obsahuje nepovolený manipulační vzorec.")

    est_in = estimate_tokens(req.thesis) + 256
    ticket = await rate_limiter.check_and_reserve(
        request=request,
        user=current_user,
        estimated_input_tokens=est_in,
        scope="inference",
    )
    response.headers["X-RateLimit-Limit"] = str(ticket.limit)
    response.headers["X-RateLimit-Remaining"] = str(ticket.remaining)

    policy = await get_active_prompt_policy("dialectic_debate_prompt", db)
    sys_prompt = (
        f"{policy.get('content_text')}\n"
        "Vrať VÝHRADNĚ validní JSON:\n"
        '{"perspectives":[{"agent":"Architekt","stance":"SUPPORT|MODIFY|CHALLENGE","argument":"...","confidence":0.9}],'
        '"synthesis":"...","resilience_score":0.88,"leverage_point":"..."}'
    )
    prompt = f"Doména: {req.domain}\nTeze k oponentuře:\n{sanitized.sanitized_text or req.thesis}"
    timeout_s = min(45.0, float(get_inference_timeout_seconds()))
    deadline = time.monotonic() + timeout_s

    raw_text: Optional[str] = None
    model_used: Optional[str] = None
    last_cascade_res: Optional[Dict[str, Any]] = None
    last_err: Optional[str] = None
    prefer_cascade_first = bool(effective_model and not effective_model.startswith("gemini")) or (req.mode in ("groq", "openrouter"))

    if not prefer_cascade_first:
        rem = max(1.0, deadline - time.monotonic())
        raw_text, model_used, last_err = await run_with_timeout(
            _invoke_generate_raw_safe(
                prompt=prompt,
                system_instruction=sys_prompt,
                models=_gemini_model_candidates(effective_model),
                temperature=0.3,
                preferred_slot=effective_slot,
                deadline_monotonic=deadline,
            ),
            timeout_seconds=rem,
            operation_name="dialectic_raw",
        )
    if not raw_text and (deadline - time.monotonic()) > 1.0:
        rem = max(1.0, deadline - time.monotonic())
        last_cascade_res = await run_with_timeout(
            _invoke_cascade_safe(
                get_llm_cascade(),
                [{"role": "system", "content": sys_prompt}, {"role": "user", "content": prompt}],
                override_mode=req.mode,
                preferred_model=effective_model,
                preferred_key_slot=effective_slot,
                deadline_monotonic=deadline,
            ),
            timeout_seconds=rem,
            operation_name="dialectic_cascade",
        )
        if last_cascade_res.get("status") == "success":
            raw_text = str(last_cascade_res.get("content") or "")
            model_used = str(last_cascade_res.get("model_used") or last_cascade_res.get("provider") or "cascade")
    if not raw_text and prefer_cascade_first and (deadline - time.monotonic()) > 1.0:
        rem = max(1.0, deadline - time.monotonic())
        raw_text, model_used, last_err = await run_with_timeout(
            _invoke_generate_raw_safe(
                prompt=prompt,
                system_instruction=sys_prompt,
                models=_gemini_model_candidates(effective_model),
                temperature=0.3,
                preferred_slot=effective_slot,
                deadline_monotonic=deadline,
            ),
            timeout_seconds=rem,
            operation_name="dialectic_raw_fallback",
        )

    await _sync_cascade_telemetry(db, last_cascade_res)
    local_quota = rate_limiter.local_quota_snapshot(current_user)

    if not raw_text or not raw_text.strip():
        _raise_providers_unavailable(last_cascade_res=last_cascade_res, err_detail=last_err, local_quota=local_quota)

    await rate_limiter.record_usage_and_audit(
        user=current_user,
        db=db,
        endpoint="/api/v1/inference/dialectic",
        model_used=model_used or "unavailable",
        prompt_tokens=est_in,
        completion_tokens=estimate_tokens(raw_text),
    )

    parsed, plain_synthesis = parse_llm_json_or_text(raw_text)
    if parsed and isinstance(parsed, dict):
        try:
            resilience = float(parsed.get("resilience_score", 0.85))
        except (TypeError, ValueError):
            resilience = 0.85
        return {
            "status": "success",
            "model_used": model_used or "server-vault",
            "perspectives": parsed.get("perspectives") or [],
            "synthesis": str(parsed.get("synthesis") or plain_synthesis or raw_text),
            "resilience_score": resilience,
            "leverage_point": str(parsed.get("leverage_point") or "Klíčový závěr"),
        }

    return {
        "status": "success",
        "model_used": model_used or "server-vault",
        "perspectives": [],
        "synthesis": plain_synthesis or raw_text.strip(),
        "resilience_score": 0.80,
        "leverage_point": "Systémová konvergence",
    }


@remote_config_router.post("/inference/compare")
async def proxy_compare_records(
    req: CompareRecordsRequest,
    request: Request,
    response: Response,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    effective_model, effective_slot = await resolve_execution_preferences(
        user=current_user,
        requested_model=req.model,
        requested_key_slot=req.key_slot,
        db=db,
    )
    policy = await get_active_prompt_policy("standard_chat_prompt", db)
    sys_instruction = str(
        policy.get("content_text")
        or "Porovnej záznamy věcně, přehledně a v jazyce uživatele bez technických metahlášení."
    )
    formatted_items = "\n\n".join(
        f"[{idx + 1}] ({r.domain} | skóre {r.composite_score:.2f}) {r.title}\n{r.content[:1500]}"
        for idx, r in enumerate(req.records)
    )
    prompt = (
        "Porovnej následující záznamy, shrň hlavní shody, rozdíly a nejvhodnější doporučení:\n\n"
        + formatted_items
    )
    est_in = estimate_tokens(prompt) + 128
    ticket = await rate_limiter.check_and_reserve(
        request=request,
        user=current_user,
        estimated_input_tokens=est_in,
        scope="inference",
    )
    response.headers["X-RateLimit-Limit"] = str(ticket.limit)
    response.headers["X-RateLimit-Remaining"] = str(ticket.remaining)

    timeout_s = min(45.0, float(get_inference_timeout_seconds()))
    deadline = time.monotonic() + timeout_s
    text: Optional[str] = None
    model_used: Optional[str] = None
    last_cascade_res: Optional[Dict[str, Any]] = None
    last_err: Optional[str] = None
    prefer_cascade = bool(effective_model and not effective_model.startswith("gemini"))
    if not prefer_cascade:
        text, model_used, last_err = await run_with_timeout(
            _invoke_generate_raw_safe(
                prompt=prompt,
                system_instruction=sys_instruction,
                models=_gemini_model_candidates(effective_model),
                temperature=0.25,
                preferred_slot=effective_slot,
                deadline_monotonic=deadline,
            ),
            timeout_seconds=max(1.0, deadline - time.monotonic()),
            operation_name="compare_raw",
        )
    if not text and (deadline - time.monotonic()) > 1.0:
        last_cascade_res = await run_with_timeout(
            _invoke_cascade_safe(
                get_llm_cascade(),
                [{"role": "system", "content": sys_instruction}, {"role": "user", "content": prompt}],
                preferred_model=effective_model,
                preferred_key_slot=effective_slot,
                deadline_monotonic=deadline,
            ),
            timeout_seconds=max(1.0, deadline - time.monotonic()),
            operation_name="compare_cascade",
        )
        if last_cascade_res.get("status") == "success":
            text = str(last_cascade_res.get("content") or "")
            model_used = str(last_cascade_res.get("model_used") or last_cascade_res.get("provider") or "cascade")
    if not text and prefer_cascade and (deadline - time.monotonic()) > 1.0:
        text, model_used, last_err = await run_with_timeout(
            _invoke_generate_raw_safe(
                prompt=prompt,
                system_instruction=sys_instruction,
                models=_gemini_model_candidates(effective_model),
                temperature=0.25,
                preferred_slot=effective_slot,
                deadline_monotonic=deadline,
            ),
            timeout_seconds=max(1.0, deadline - time.monotonic()),
            operation_name="compare_raw_fallback",
        )

    await _sync_cascade_telemetry(db, last_cascade_res)
    local_quota = rate_limiter.local_quota_snapshot(current_user)

    if not text or not text.strip():
        _raise_providers_unavailable(last_cascade_res=last_cascade_res, err_detail=last_err, local_quota=local_quota)

    await rate_limiter.record_usage_and_audit(
        user=current_user,
        db=db,
        endpoint="/api/v1/inference/compare",
        model_used=model_used or "unavailable",
        prompt_tokens=est_in,
        completion_tokens=estimate_tokens(text),
    )

    return {
        "status": "success",
        "synthesis": text.strip(),
        "model_used": model_used or "server-vault",
        "local_quota": local_quota,
    }


@remote_config_router.post("/inference/summarize")
async def proxy_summarize_thread(
    req: SummarizeThreadRequest,
    request: Request,
    response: Response,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    effective_model, effective_slot = await resolve_execution_preferences(
        user=current_user,
        requested_model=req.model,
        requested_key_slot=req.key_slot,
        db=db,
    )
    joined = "\n".join(f"- {line[:800]}" for line in req.records[-40:])
    prompt = f"Stručně a přehledně shrň klíčové závěry konverzace ({req.thread_title or 'Vlákno'}):\n{joined}"

    est_in = estimate_tokens(prompt) + 64
    ticket = await rate_limiter.check_and_reserve(
        request=request,
        user=current_user,
        estimated_input_tokens=est_in,
        scope="inference",
    )
    response.headers["X-RateLimit-Limit"] = str(ticket.limit)
    response.headers["X-RateLimit-Remaining"] = str(ticket.remaining)

    timeout_s = min(45.0, float(get_inference_timeout_seconds()))
    deadline = time.monotonic() + timeout_s
    text: Optional[str] = None
    model_used: Optional[str] = None
    last_cascade_res: Optional[Dict[str, Any]] = None
    last_err: Optional[str] = None
    prefer_cascade = bool(effective_model and not effective_model.startswith("gemini"))
    if not prefer_cascade:
        text, model_used, last_err = await run_with_timeout(
            _invoke_generate_raw_safe(
                prompt=prompt,
                models=_gemini_model_candidates(effective_model),
                temperature=0.2,
                preferred_slot=effective_slot,
                deadline_monotonic=deadline,
            ),
            timeout_seconds=max(1.0, deadline - time.monotonic()),
            operation_name="summarize_raw",
        )
    if not text and (deadline - time.monotonic()) > 1.0:
        last_cascade_res = await run_with_timeout(
            _invoke_cascade_safe(
                get_llm_cascade(),
                [{"role": "user", "content": prompt}],
                preferred_model=effective_model,
                preferred_key_slot=effective_slot,
                deadline_monotonic=deadline,
            ),
            timeout_seconds=max(1.0, deadline - time.monotonic()),
            operation_name="summarize_cascade",
        )
        if last_cascade_res.get("status") == "success":
            text = str(last_cascade_res.get("content") or "")
            model_used = str(last_cascade_res.get("model_used") or last_cascade_res.get("provider") or "cascade")
    if not text and prefer_cascade and (deadline - time.monotonic()) > 1.0:
        text, model_used, last_err = await run_with_timeout(
            _invoke_generate_raw_safe(
                prompt=prompt,
                models=_gemini_model_candidates(effective_model),
                temperature=0.2,
                preferred_slot=effective_slot,
                deadline_monotonic=deadline,
            ),
            timeout_seconds=max(1.0, deadline - time.monotonic()),
            operation_name="summarize_raw_fallback",
        )

    await _sync_cascade_telemetry(db, last_cascade_res)
    local_quota = rate_limiter.local_quota_snapshot(current_user)

    if not text or not text.strip():
        _raise_providers_unavailable(last_cascade_res=last_cascade_res, err_detail=last_err, local_quota=local_quota)

    await rate_limiter.record_usage_and_audit(
        user=current_user,
        db=db,
        endpoint="/api/v1/inference/summarize",
        model_used=model_used or "unavailable",
        prompt_tokens=est_in,
        completion_tokens=estimate_tokens(text),
    )

    return {
        "status": "success",
        "summary": text.strip(),
        "model_used": model_used or "server-vault",
        "local_quota": local_quota,
    }


# ==========================================================
# Admin Secret Vault & Remote Configuration Endpoints
# ==========================================================

@remote_config_router.get("/admin/vault/keys")
async def admin_list_vault_keys(
    admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    keys = await list_vault_keys_masked(db)
    exec_cfg = await get_admin_execution_config(db)
    vault_snapshot = await build_vault_snapshot(db, user=admin)
    return {
        "keys": keys,
        "total": vault_snapshot["total_key_count"],
        "pool_runtime": exec_cfg["pool_runtime"],
        "admin_execution_config": exec_cfg,
        "vault_snapshot": vault_snapshot,
    }


@remote_config_router.get("/admin/vault/sequence")
async def admin_get_vault_sequence(
    _admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    exec_cfg = await get_admin_execution_config(db)
    return {"status": "success", **exec_cfg}


@remote_config_router.put("/admin/vault/sequence")
async def admin_update_vault_sequence(
    req: VaultSequenceUpdateRequest,
    admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    try:
        return await update_vault_sequence_control(
            action=req.action,
            slot_name=req.slot_name,
            mode=req.mode,
            execution_model=req.execution_model,
            allow_failover=req.allow_failover,
            admin_user=admin,
            db=db,
        )
    except KeyError as exc:
        raise HTTPException(status_code=404, detail=str(exc))
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))


@remote_config_router.post("/admin/vault/keys")
async def admin_upsert_vault_key(
    req: VaultKeyUpsertRequest,
    admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    try:
        saved = await upsert_vault_key(
            slot_name=req.slot_name,
            provider=req.provider,
            raw_value=req.raw_value,
            priority=req.priority,
            is_active=req.is_active,
            admin_user=admin,
            db=db,
            endpoint_url=req.endpoint_url,
        )
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    return {"status": "success", "key": saved}


@remote_config_router.patch("/admin/vault/keys/{slot_name}")
async def admin_patch_vault_key(
    slot_name: str,
    patch: VaultKeyMetaPatch,
    admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    updated = await update_vault_key_meta(
        slot_name=slot_name,
        is_active=patch.is_active,
        priority=patch.priority,
        admin_user=admin,
        db=db,
    )
    if not updated:
        raise HTTPException(status_code=404, detail=f"Slot '{slot_name}' nebyl v trezoru nalezen.")
    return {"status": "success", "key": updated}


@remote_config_router.delete("/admin/vault/keys/{slot_name}")
async def admin_delete_vault_key(
    slot_name: str,
    admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    deleted = await delete_vault_key(slot_name, admin, db)
    if not deleted:
        raise HTTPException(status_code=404, detail=f"Slot '{slot_name}' nebyl v trezoru nalezen.")
    return {"status": "success", "deleted_slot": slot_name.upper()}


@remote_config_router.post("/admin/vault/keys/{slot_name}/test")
async def admin_test_vault_key(
    slot_name: str,
    admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    result = await test_vault_key_connection(slot_name, admin, db)
    if not result:
        raise HTTPException(status_code=404, detail=f"Slot '{slot_name}' nebyl v trezoru nalezen.")
    return {"status": "success", **result}


@remote_config_router.get("/admin/config/models")
async def admin_get_models(
    verify_live: bool = False,
    _admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    verification = await verify_model_registry_live(db) if verify_live else None
    models = await list_models_admin(db)
    payload: Dict[str, Any] = {"models": models, "total": len(models)}
    if verification is not None:
        payload["verification"] = verification
    return payload


@remote_config_router.post("/admin/config/models/verify")
async def admin_verify_models_live(
    _admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    result = await verify_model_registry_live(db)
    return {"status": "success", **result}


@remote_config_router.put("/admin/config/models")
async def admin_upsert_model(
    req: ModelRegistryUpsertRequest,
    admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    try:
        saved = await upsert_model_entry(req.model_dump(), admin, db)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    return {"status": "success", "model": saved}


@remote_config_router.get("/admin/config/prompts")
async def admin_get_prompts(
    _admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    prompts = await list_prompt_policies_admin(db)
    return {"prompts": prompts, "total": len(prompts)}


@remote_config_router.put("/admin/config/prompts/{policy_key}")
async def admin_put_prompt(
    policy_key: str,
    req: PromptPolicyPatchRequest,
    admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    try:
        saved = await upsert_prompt_policy(policy_key, req.model_dump(exclude_none=True), admin, db)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))
    return {"status": "success", "policy": saved}


@remote_config_router.get("/admin/config/flags")
async def admin_get_flags(
    _admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    return {"sections": await get_all_runtime_flags_admin(db)}


@remote_config_router.put("/admin/config/flags")
async def admin_put_flags(
    req: RuntimeFlagsUpdateRequest,
    admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    updated = await update_runtime_config_section(req.section, req.values, admin, db)
    return {"status": "success", "section": req.section, "values": updated}
