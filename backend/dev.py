from typing import Any, Dict, Optional

from fastapi import APIRouter, Depends
from pydantic import BaseModel, ConfigDict, Field
from backend.admin_router import get_current_admin
from backend.auth_router import get_current_user
from backend.models import User
from backend.token_service import token_telemetry_service

dev_router = APIRouter(prefix="/api/dev", tags=["Development & Diagnostics"])
router = dev_router


class EstimateTokensRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    query: str = Field(default="", max_length=16000)
    include_system_prompt: bool = True
    include_memory_context: bool = True


class DevFeedbackRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    rating: Optional[int] = Field(default=None, ge=1, le=5)
    comment: str = Field(default="", max_length=2000)
    category: Optional[str] = Field(default="general", max_length=64)


def track_token_usage(usage: Dict[str, Any]) -> None:
    """Zapisuje spotřebu tokenů z routerů přímo do sdíleného token_telemetry_service."""
    prompt_tokens = max(0, int(usage.get("prompt_tokens", 0) or 0))
    completion_tokens = max(0, int(usage.get("completion_tokens", 0) or 0))
    query_preview = str(usage.get("query_preview", "") or "engine_router")
    domain = str(usage.get("domain", "SYSTEMS_INTELLIGENCE") or "SYSTEMS_INTELLIGENCE")
    token_telemetry_service.record_usage(
        prompt_tokens=prompt_tokens,
        completion_tokens=completion_tokens,
        query_preview=query_preview,
        domain=domain,
    )


@dev_router.get("/token-telemetry")
async def get_token_telemetry(current_user: User = Depends(get_current_user)):
    """Vrací kumulativní statistiky spotřeby tokenů pro aktuální instanci."""
    return token_telemetry_service.get_telemetry().to_dict()


@dev_router.post("/estimate-tokens")
async def estimate_query_tokens(payload: EstimateTokensRequest, current_user: User = Depends(get_current_user)):
    """Vypočítá předpokládanou spotřebu tokenů pro zadaný dotaz."""
    return token_telemetry_service.estimate_query_tokens(
        query=payload.query,
        include_system_prompt=payload.include_system_prompt,
        include_memory_context=payload.include_memory_context,
    )


@dev_router.post("/reset-tokens")
async def reset_token_telemetry(current_admin: User = Depends(get_current_admin)):
    """Resetuje relaci počítadla tokenů (pouze ADMIN_OPERATOR)."""
    token_telemetry_service.reset_telemetry()
    return {"status": "reset_successful", "message": "Počítadlo tokenů bylo vynulováno."}


@dev_router.post("/feedback")
async def log_feedback(feedback: Any, current_user: User = Depends(get_current_user)):
    """Zaznamená vývojářskou zpětnou vazbu přes jediný připojený /api/dev router."""
    if isinstance(feedback, DevFeedbackRequest):
        category = feedback.category
    elif isinstance(feedback, dict):
        category = str(feedback.get("category") or "general")[:64]
    else:
        category = "general"
    return {"status": "captured", "category": category}


get_telemetry = get_token_telemetry
reset_telemetry = reset_token_telemetry
