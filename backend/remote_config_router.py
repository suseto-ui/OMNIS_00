"""
O.M.N.I.S. Remote Config, AI Inference Proxy & Admin Secret Vault Router
"""

from __future__ import annotations

import json
import logging
import re
from typing import Any, Dict, List, Optional

from fastapi import APIRouter, Depends, HTTPException, Response, status
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from backend.admin_router import get_current_admin
from backend.app.llm_cascade import get_llm_cascade
from backend.auth_router import get_current_user
from backend.database import get_db
from backend.gemini_service import cognitive_service
from backend.models import User
from backend.security import sanitize_prompt
from backend.vault_config_service import (
    build_bootstrap_payload,
    build_client_gate_payload,
    delete_vault_key,
    get_active_prompt_policy,
    get_all_runtime_flags_admin,
    list_models_admin,
    list_prompt_policies_admin,
    list_vault_keys_masked,
    test_vault_key_connection,
    update_runtime_config_section,
    update_user_preferences,
    update_vault_key_meta,
    upsert_model_entry,
    upsert_prompt_policy,
    upsert_vault_key,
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


class VisionOcrRequest(BaseModel):
    image_base64: str = Field(..., min_length=8)
    mime_type: str = Field(default="image/jpeg")
    mode: str = Field(default="general")  # general | legal_audit


class DocumentExtractRequest(BaseModel):
    data_base64: str = Field(..., min_length=8)
    mime_type: str = Field(default="application/pdf")
    filename: Optional[str] = None


class DialecticRequest(BaseModel):
    thesis: str = Field(..., min_length=2, max_length=12000)
    domain: str = Field(default="SYSTEMS_INTELLIGENCE")
    mode: Optional[str] = None


class ComparisonRecordSpec(BaseModel):
    id: str = ""
    title: str = ""
    content: str = ""
    domain: str = "SYSTEMS_INTELLIGENCE"
    composite_score: float = 0.5


class CompareRecordsRequest(BaseModel):
    records: List[ComparisonRecordSpec] = Field(..., min_length=2, max_length=12)


class SummarizeThreadRequest(BaseModel):
    records: List[str] = Field(..., min_length=1, max_length=200)
    thread_title: Optional[str] = None


class VaultKeyUpsertRequest(BaseModel):
    slot_name: str = Field(..., min_length=2, max_length=80)
    provider: str = Field(..., min_length=2, max_length=40)
    raw_value: str = Field(..., min_length=6, max_length=512)
    priority: int = Field(default=100, ge=1, le=9999)
    is_active: bool = Field(default=True)


class VaultKeyMetaPatch(BaseModel):
    is_active: Optional[bool] = None
    priority: Optional[int] = Field(default=None, ge=1, le=9999)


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
    cleaned = re.sub(r"```(?:json)?\s*(.*?)\s*```", r"\1", text, flags=re.DOTALL).strip()
    start = cleaned.find("{")
    end = cleaned.rfind("}")
    if start == -1 or end == -1 or end < start:
        return None
    try:
        return json.loads(cleaned[start : end + 1])
    except Exception:
        return None


@remote_config_router.post("/inference/vision-ocr")
async def proxy_vision_ocr(
    req: VisionOcrRequest,
    _current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    policy = await get_active_prompt_policy("vision_ocr_prompt", db)
    legal_policy = await get_active_prompt_policy("legal_ocr_rules", db)
    sys_prompt = str(policy.get("content_text") or "Extrahuj přesně viditelný text a strukturu obrazu.")
    if req.mode == "legal_audit":
        keywords = ", ".join((legal_policy.get("config_json") or {}).get("flag_keywords") or [])
        sys_prompt += f"\nProveď i kontrolu rizikových ujednání (klíčové indikátory: {keywords})."

    text, model_used, err = await cognitive_service.generate_raw_text(
        prompt="Analyzuj přiložený obraz a vrať přesný přepis i zjištěné struktury.",
        system_instruction=sys_prompt,
        temperature=0.1,
        inline_data_b64=req.image_base64,
        inline_mime=req.mime_type,
    )
    if not text:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail=err or "Serverová Vision OCR služba není momentálně dostupná.",
        )
    return {
        "status": "success",
        "text": text,
        "model_used": model_used or "gemini-vision-server",
        "mode": req.mode,
    }


@remote_config_router.post("/inference/document-extract")
async def proxy_document_extract(
    req: DocumentExtractRequest,
    _current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    policy = await get_active_prompt_policy("document_extract_prompt", db)
    sys_prompt = str(policy.get("content_text") or "Extrahuj čistý strukturovaný text dokumentu.")
    doc_label = req.filename or "dokument"
    text, model_used, err = await cognitive_service.generate_raw_text(
        prompt=f"Extrahuj veškerý text a klíčové sekce z přiloženého souboru '{doc_label}'.",
        system_instruction=sys_prompt,
        temperature=0.1,
        inline_data_b64=req.data_base64,
        inline_mime=req.mime_type,
    )
    if not text:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail=err or "Serverová extrakce dokumentů není momentálně dostupná.",
        )
    return {
        "status": "success",
        "text": text,
        "model_used": model_used or "gemini-document-server",
        "filename": doc_label,
    }


@remote_config_router.post("/inference/dialectic")
async def proxy_dialectic_debate(
    req: DialecticRequest,
    _current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    sanitized = sanitize_prompt(req.thesis)
    if not sanitized.is_safe:
        raise HTTPException(status_code=400, detail="Teze obsahuje nepovolený manipulační vzorec.")

    policy = await get_active_prompt_policy("dialectic_debate_prompt", db)
    sys_prompt = (
        f"{policy.get('content_text')}\n"
        "Vrať VÝHRADNĚ validní JSON:\n"
        '{"perspectives":[{"agent":"Architekt","stance":"SUPPORT|MODIFY|CHALLENGE","argument":"...","confidence":0.9}],'
        '"synthesis":"...","resilience_score":0.88,"leverage_point":"..."}'
    )
    prompt = f"Doména: {req.domain}\nTeze k oponentuře:\n{sanitized.sanitized_text or req.thesis}"

    raw_text, model_used, _err = await cognitive_service.generate_raw_text(
        prompt=prompt,
        system_instruction=sys_prompt,
        temperature=0.3,
    )
    if not raw_text:
        cascade_res = await get_llm_cascade().generate_completion(
            [{"role": "system", "content": sys_prompt}, {"role": "user", "content": prompt}],
            override_mode=req.mode,
        )
        if cascade_res.get("status") == "success":
            raw_text = str(cascade_res.get("content") or "")
            model_used = str(cascade_res.get("provider") or "cascade")

    parsed = _extract_json_block(raw_text) if raw_text else None
    if parsed and isinstance(parsed, dict):
        return {
            "status": "success",
            "model_used": model_used or "server-vault",
            "perspectives": parsed.get("perspectives") or [],
            "synthesis": str(parsed.get("synthesis") or raw_text),
            "resilience_score": float(parsed.get("resilience_score", 0.85)),
            "leverage_point": str(parsed.get("leverage_point") or "Synchronizace 8D tenzoru"),
        }

    if raw_text:
        return {
            "status": "success",
            "model_used": model_used or "server-vault",
            "perspectives": [],
            "synthesis": raw_text,
            "resilience_score": 0.80,
            "leverage_point": "Systémová konvergence",
        }

    # Deterministický záložní dialektický závěr ze serveru
    return {
        "status": "fallback",
        "model_used": "deterministic_server_kernel",
        "perspectives": [
            {
                "agent": "Architekt",
                "stance": "SUPPORT",
                "argument": f"Teze v doméně {req.domain} je strukturálně kompatibilní s 5-fázovou dekonstrukcí.",
                "confidence": 0.86,
            },
            {
                "agent": "Skeptik",
                "stance": "MODIFY",
                "argument": "Nutné ošetřit kaskádové SPOF body a limitní zátěž.",
                "confidence": 0.82,
            },
        ],
        "synthesis": f"Deterministická dialektická syntéza pro doménu {req.domain}: návrh vyžaduje striktní kontrolu hranic selhání.",
        "resilience_score": 0.78,
        "leverage_point": "Validace hraničních podmínek a obvodových jističů.",
    }


@remote_config_router.post("/inference/compare")
async def proxy_compare_records(
    req: CompareRecordsRequest,
    _current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    master = await get_active_prompt_policy("master_system_prompt", db)
    formatted_items = "\n\n".join(
        f"[{idx + 1}] ({r.domain} | skóre {r.composite_score:.2f}) {r.title}\n{r.content[:1500]}"
        for idx, r in enumerate(req.records)
    )
    prompt = (
        "Porovnej následující záznamy v kontextu 8D Matice dopadů, odhal shody, rozpory a nejvyšší pákový bod:\n\n"
        + formatted_items
    )
    text, model_used, _err = await cognitive_service.generate_raw_text(
        prompt=prompt,
        system_instruction=str(master.get("content_text") or ""),
        temperature=0.25,
    )
    if not text:
        cascade_res = await get_llm_cascade().generate_completion([{"role": "user", "content": prompt}])
        if cascade_res.get("status") == "success":
            text = str(cascade_res.get("content") or "")
            model_used = str(cascade_res.get("provider") or "cascade")

    if not text:
        avg_score = sum(r.composite_score for r in req.records) / max(1, len(req.records))
        text = (
            f"### Serverové srovnání ({len(req.records)} záznamů)\n"
            f"- Průměrné 8D kompozitní skóre: **{avg_score:.2f}**\n"
            "- Doporučení: Upřednostněte variantu s nejvyšší technologickou a bezpečnostní stabilitou."
        )
        model_used = "deterministic_server_compare"

    return {
        "status": "success",
        "synthesis": text,
        "model_used": model_used or "server-vault",
    }


@remote_config_router.post("/inference/summarize")
async def proxy_summarize_thread(
    req: SummarizeThreadRequest,
    _current_user: User = Depends(get_current_user),
) -> Dict[str, Any]:
    joined = "\n".join(f"- {line[:800]}" for line in req.records[-40:])
    prompt = f"Stručně a exekutivně shrň klíčové závěry a rozhodnutí konverzace ({req.thread_title or 'Vlákno'}):\n{joined}"

    text, model_used, _err = await cognitive_service.generate_raw_text(prompt=prompt, temperature=0.2)
    if not text:
        cascade_res = await get_llm_cascade().generate_completion([{"role": "user", "content": prompt}])
        if cascade_res.get("status") == "success":
            text = str(cascade_res.get("content") or "")
            model_used = str(cascade_res.get("provider") or "cascade")
    if not text:
        text = f"Souhrn vlákna ({len(req.records)} záznamů): hlavní body byly archivovány v databázové paměti."
        model_used = "deterministic_server_summary"

    return {"status": "success", "summary": text, "model_used": model_used or "server-vault"}


# ==========================================================
# Admin Secret Vault & Remote Configuration Endpoints
# ==========================================================

@remote_config_router.get("/admin/vault/keys")
async def admin_list_vault_keys(
    _admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    keys = await list_vault_keys_masked(db)
    return {"keys": keys, "total": len(keys), "pool_runtime": cognitive_service.key_pool.get_pool_status()}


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
    _admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    models = await list_models_admin(db)
    return {"models": models, "total": len(models)}


@remote_config_router.put("/admin/config/models")
async def admin_upsert_model(
    req: ModelRegistryUpsertRequest,
    admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> Dict[str, Any]:
    saved = await upsert_model_entry(req.model_dump(), admin, db)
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
    saved = await upsert_prompt_policy(policy_key, req.model_dump(exclude_none=True), admin, db)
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
