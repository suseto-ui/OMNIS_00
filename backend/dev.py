from fastapi import APIRouter, Depends
from pydantic import BaseModel, ConfigDict, Field
from backend.admin_router import get_current_admin
from backend.auth_router import get_current_user
from backend.models import User
from backend.token_service import token_telemetry_service

dev_router = APIRouter(prefix="/api/dev", tags=["Development & Diagnostics"])


class EstimateTokensRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    query: str = Field(default="", max_length=16000)
    include_system_prompt: bool = True
    include_memory_context: bool = True


@dev_router.get("/token-telemetry")
async def get_token_telemetry(current_user: User = Depends(get_current_user)):
    """Vrací kumulativní statistiky spotřeby tokenů pro aktuální instanci."""
    return token_telemetry_service.get_telemetry()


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