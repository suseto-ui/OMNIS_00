import json
import logging
from typing import Optional

import httpx
from fastapi import APIRouter, Depends
from sqlalchemy import text
from sqlalchemy.ext.asyncio import AsyncSession

from backend.admin_router import get_current_admin
from backend.database import get_db
from backend.models import User

logger = logging.getLogger("omnis.system")
system_router = APIRouter(tags=["System"])


@system_router.get("/healthz")
@system_router.get("/api/health")
@system_router.get("/api/health-check")
async def health_check() -> dict[str, str]:
    """Unified Non-GCP health check endpoint for Docker Compose, Caddy, and mobile clients."""
    return {
        "status": "healthy",
        "service": "OMNIS by Suseto",
        "version": "4.5.0",
        "infrastructure": "100_percent_open_source_zero_cost_pg17",
    }


@system_router.get("/api/system/db-check")
async def db_check(
    _admin: User = Depends(get_current_admin),
    db: AsyncSession = Depends(get_db),
) -> dict[str, str]:
    """Checks the live connectivity status of the PostgreSQL 17 instance."""
    try:
        from backend.database import engine

        if engine is None:
            return {"status": "offline", "reason": "No database URL configured"}

        await db.execute(text("SELECT 1"))
        return {"status": "online"}
    except Exception as e:
        logger.warning("Database connectivity check failed: %s", e)
        return {"status": "offline", "reason": "Database connectivity check failed"}


@system_router.get("/api/system/gemini-check")
async def gemini_check(_admin: User = Depends(get_current_admin)) -> dict:
    """
    Live diagnostics endpoint for verifying GEMINI_API_KEY validity,
    multi-key failover pool status, quota exhaustion (402/429), and model access.
    """
    try:
        from backend.gemini_service import CANONICAL_GEMINI_MODELS, key_pool

        pool_status = key_pool.get_pool_status()
        sequence_state = key_pool.get_sequence_state()
        active_entry = key_pool.get_active_entry()
    except Exception:
        key_pool = None
        CANONICAL_GEMINI_MODELS = ("gemini-3.5-flash", "gemini-2.5-flash", "gemini-flash-latest", "gemini-3.1-pro-preview")
        pool_status = []
        sequence_state = {}
        active_entry = None

    if not active_entry:
        return {
            "configured": False,
            "status": "MISSING_KEY",
            "message": "V Server Vaultu (PostgreSQL 17) ani v konfiguraci .env nebyl nalezen žádný aktivní LLM API klíč.",
            "action": (
                "Přidejte klíč v Admin Hubu -> Server Vault (POST /api/v1/admin/vault/keys) "
                "nebo nastavte GEMINI_API_KEY, GEMINI_API_KEY_2, GEMINI_API_KEY_3 či GEMINI_API_KEYS v .env."
            ),
        }

    api_key = active_entry.raw_key
    masked = active_entry.masked
    active_name = active_entry.name
    test_models = list(CANONICAL_GEMINI_MODELS)
    last_err: Optional[Exception] = None
    last_http_status: Optional[int] = None
    last_err_body: str = ""
    last_model_tested = test_models[0]

    async with httpx.AsyncClient(timeout=10.0) as client:
        for model_name in test_models:
            last_model_tested = model_name
            url = f"https://generativelanguage.googleapis.com/v1beta/models/{model_name}:generateContent"
            try:
                resp = await client.post(
                    url,
                    json={"contents": [{"parts": [{"text": "ping"}]}]},
                    headers={
                        "Content-Type": "application/json",
                        "x-goog-api-key": api_key,
                    },
                )
                if resp.status_code == 200:
                    if key_pool:
                        key_pool.mark_success(active_entry)
                    return {
                        "configured": True,
                        "pool_size": len(pool_status),
                        "active_key": active_name,
                        "key_preview": masked,
                        "model_tested": model_name,
                        "status": "ACTIVE_HEALTHY",
                        "http_code": 200,
                        "message": f"Klíč {active_name} je platný a funkční. Spojení s modelem {model_name} bylo úspěšně ověřeno.",
                        "sequence_state": key_pool.get_sequence_state() if key_pool else sequence_state,
                        "key_pool": key_pool.get_pool_status() if key_pool else pool_status,
                    }

                last_http_status = resp.status_code
                last_err_body = resp.text
                if resp.status_code in (402, 429):
                    break
                continue
            except Exception as exc:
                last_err = exc
                continue

    if last_http_status is not None:
        body = last_err_body
        try:
            err_json = json.loads(body)
            api_message = err_json.get("error", {}).get("message", body)
            api_status = err_json.get("error", {}).get("status", str(last_http_status))
        except Exception:
            api_message = body
            api_status = str(last_http_status)

        if key_pool:
            key_pool.mark_exhausted(active_entry, api_message)
            pool_status = key_pool.get_pool_status()
            next_active = key_pool.get_active_entry()
        else:
            next_active = None

        if last_http_status == 402 or "depleted" in api_message.lower():
            return {
                "configured": True,
                "pool_size": len(pool_status),
                "active_key": active_name,
                "next_key": next_active.name if next_active else None,
                "key_preview": masked,
                "model_tested": last_model_tested,
                "status": "DEPLETED_PREPAYMENT_CREDITS",
                "http_code": 402,
                "google_status": api_status,
                "google_message": api_message,
                "explanation": f"Předplacený kredit pro {active_name} byl vyčerpán. Systém automaticky rotuje na další klíč v serverovém trezoru.",
                "action": "Doplňte kredit u poskytovatele API nebo přidejte/aktivujte záložní klíč v Admin Hub -> Server Vault (případně GEMINI_API_KEY_2, GEMINI_API_KEY_3 v .env).",
                "key_pool": pool_status,
            }
        elif last_http_status == 429:
            return {
                "configured": True,
                "pool_size": len(pool_status),
                "active_key": active_name,
                "next_key": next_active.name if next_active else None,
                "key_preview": masked,
                "model_tested": last_model_tested,
                "status": "RATE_LIMIT_EXCEEDED",
                "http_code": 429,
                "google_status": api_status,
                "google_message": api_message,
                "explanation": f"Byla překročena minutová kvóta pro {active_name}. Systém rotuje na další klíč v serverovém fondu.",
                "action": "Počkejte 30-60 sekund nebo pokračujte s dalším klíčem.",
                "key_pool": pool_status,
            }
        else:
            return {
                "configured": True,
                "pool_size": len(pool_status),
                "active_key": active_name,
                "key_preview": masked,
                "model_tested": last_model_tested,
                "status": "API_ERROR",
                "http_code": last_http_status,
                "google_status": api_status,
                "google_message": api_message,
                "key_pool": pool_status,
            }

    if last_err:
        logger.warning("Gemini diagnostics network failure on %s: %s", last_model_tested, last_err)
    return {
        "configured": True,
        "pool_size": len(pool_status),
        "active_key": active_name,
        "key_preview": masked,
        "status": "NETWORK_TIMEOUT",
        "message": "Chyba při testu spojení se vzdáleným modelem.",
        "key_pool": pool_status,
    }
