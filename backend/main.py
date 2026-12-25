"""
O.M.N.I.S. Core FastAPI Backend Application
Handles queries, cognitive processes, Impact Matrix evaluations, and autopoietic memory loops.
"""

from __future__ import annotations

import json
import logging
import os
import time
import uuid
from contextlib import asynccontextmanager
from datetime import datetime, timezone
from typing import AsyncGenerator, Dict, List

from fastapi import APIRouter, Depends, FastAPI, HTTPException, Request, Response, status
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, JSONResponse
from pydantic import BaseModel, ConfigDict, Field, field_validator
from sqlalchemy import delete as sql_delete, select, text
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.ext.asyncio import AsyncSession
from sqlalchemy.orm import selectinload

import backend.database as db_module
from backend.config import OmnisSettings, get_settings, is_production_env
from backend.database import DatabaseUnavailableError, get_db, init_db, is_mock_session, set_pg_rls_context
from backend.security.in_memory_store import fs_delete_doc, fs_get_doc, fs_list_collection, fs_set_doc
from backend.models import Conversation, Message, User
from backend.schemas import (
    MessageSchema,
    ThreadCreateRequest,
    ThreadDetailResponse,
    ThreadUpdateRequest,
)
from backend import (
    admin_router,
    apex_router,
    audit_router,
    autopoiesis_router,
    cognitive_router,
    dashboard_router,
    dev_router,
    engine_router,
    epistemic_router,
    memory_router,
    multi_agent_router,
    phase4_router,
    sync_router,
    system_router,
)
from backend.admin_users_router import router as admin_users_router
from backend.audit_router import akge_router
from backend.auth_router import get_current_user, router as auth_router, user_router
from backend.remote_config_router import remote_config_router
from backend.routers import inference_router, omnis_v3_router
from backend.security.rate_limit_guard import (
    CascadeInferenceRequest,
    estimate_messages_tokens,
    estimate_tokens,
    get_inference_timeout_seconds,
    rate_limiter,
    run_with_timeout,
    validate_model_against_registry,
)

logging.basicConfig(level=logging.INFO)
logger = logging.getLogger("omnis.api")

# ==========================================================
# Thread Persistence Router (Database Persistence Layer)
# ==========================================================
thread_router = APIRouter(prefix="/api/threads", tags=["Thread Persistence"])


def _fs_thread_to_response(doc: dict) -> ThreadDetailResponse:
    created_raw = doc.get("created_at")
    updated_raw = doc.get("updated_at")
    created_dt = datetime.fromisoformat(created_raw) if isinstance(created_raw, str) else datetime.now(timezone.utc)
    updated_dt = datetime.fromisoformat(updated_raw) if isinstance(updated_raw, str) else created_dt
    return ThreadDetailResponse(
        id=str(doc.get("id") or doc.get("sessionId")),
        title=str(doc.get("title") or "Bez názvu"),
        ontology_domain=str(doc.get("ontology_domain") or doc.get("domain") or "SYSTEMS_INTELLIGENCE"),
        messages=[],
        created_at=created_dt,
        updated_at=updated_dt,
    )


@thread_router.get("", response_model=List[ThreadDetailResponse])
@thread_router.get("/", response_model=List[ThreadDetailResponse])
async def list_threads(
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
):
    """Seznam konverzačních vláken přihlášeného uživatele."""
    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        docs = fs_list_collection("omnis_sessions", filters={"user_id": str(current_user.id)})
        docs.sort(key=lambda d: str(d.get("updated_at") or ""), reverse=True)
        return [_fs_thread_to_response(d) for d in docs]

    await set_pg_rls_context(db, str(current_user.id), current_user.role)
    stmt = (
        select(Conversation)
        .options(selectinload(Conversation.messages))
        .where(Conversation.user_id == current_user.id)
        .order_by(Conversation.updated_at.desc())
    )
    result = await db.execute(stmt)
    conversations = result.scalars().all()

    response = []
    for conv in conversations:
        response.append(
            ThreadDetailResponse(
                id=str(conv.id),
                title=conv.title or "Bez názvu",
                ontology_domain=conv.ontology_domain or "SYSTEMS_INTELLIGENCE",
                messages=[
                    MessageSchema(
                        id=str(m.id),
                        conversation_id=str(m.conversation_id),
                        role=m.role,
                        content=m.content,
                        cognitive_thoughts=m.cognitive_thoughts,
                        follow_up_questions=m.follow_up_questions,
                        created_at=m.created_at,
                    )
                    for m in (conv.messages or [])
                ],
                created_at=conv.created_at,
                updated_at=conv.updated_at,
            )
        )
    return response


@thread_router.post("", response_model=ThreadDetailResponse, status_code=status.HTTP_201_CREATED)
@thread_router.post("/", response_model=ThreadDetailResponse, status_code=status.HTTP_201_CREATED)
async def create_thread(
    req: ThreadCreateRequest,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
):
    """Vytvořit nové konverzační vlákno pro přihlášeného uživatele."""
    conv_id = str(uuid.uuid4())
    now = datetime.now(timezone.utc)
    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        fs_set_doc(
            "omnis_sessions",
            conv_id,
            {
                "id": conv_id,
                "sessionId": conv_id,
                "user_id": str(current_user.id),
                "userId": str(current_user.id),
                "title": req.title,
                "ontology_domain": req.ontology_domain,
                "created_at": now.isoformat(),
                "updated_at": now.isoformat(),
            },
            merge=True,
        )
        return ThreadDetailResponse(
            id=conv_id,
            title=req.title,
            ontology_domain=req.ontology_domain,
            messages=[],
            created_at=now,
            updated_at=now,
        )

    await set_pg_rls_context(db, str(current_user.id), current_user.role)
    conv = Conversation(
        id=conv_id,
        user_id=current_user.id,
        title=req.title,
        ontology_domain=req.ontology_domain,
        created_at=now,
        updated_at=now,
    )
    db.add(conv)
    try:
        await db.commit()
    except Exception:
        await db.rollback()
        raise
    return ThreadDetailResponse(
        id=conv_id,
        title=req.title,
        ontology_domain=req.ontology_domain,
        messages=[],
        created_at=now,
        updated_at=now,
    )


@thread_router.get("/{thread_id}", response_model=ThreadDetailResponse)
async def get_thread(
    thread_id: str,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
):
    """Detail konkrétního vlákna včetně historie zpráv."""
    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        doc = fs_get_doc("omnis_sessions", thread_id)
        if not doc:
            raise HTTPException(status_code=404, detail=f"Vlákno {thread_id} nebylo nalezeno.")
        if doc.get("user_id") != str(current_user.id) and current_user.role != "ADMIN_OPERATOR":
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Přístup k vláknu zamítnut.")
        return _fs_thread_to_response(doc)

    await set_pg_rls_context(db, str(current_user.id), current_user.role)
    stmt = (
        select(Conversation)
        .options(selectinload(Conversation.messages))
        .where(Conversation.id == thread_id)
    )
    result = await db.execute(stmt)
    conv = result.scalar_one_or_none()
    if not conv:
        raise HTTPException(status_code=404, detail=f"Vlákno {thread_id} nebylo nalezeno.")
    if conv.user_id != current_user.id and current_user.role != "ADMIN_OPERATOR":
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Přístup k vláknu zamítnut.")

    return ThreadDetailResponse(
        id=str(conv.id),
        title=conv.title or "Bez názvu",
        ontology_domain=conv.ontology_domain or "SYSTEMS_INTELLIGENCE",
        messages=[
            MessageSchema(
                id=str(m.id),
                conversation_id=str(m.conversation_id),
                role=m.role,
                content=m.content,
                cognitive_thoughts=m.cognitive_thoughts,
                follow_up_questions=m.follow_up_questions,
                created_at=m.created_at,
            )
            for m in (conv.messages or [])
        ],
        created_at=conv.created_at,
        updated_at=conv.updated_at,
    )


@thread_router.put("/{thread_id}", response_model=ThreadDetailResponse)
async def update_thread(
    thread_id: str,
    req: ThreadUpdateRequest,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
):
    """Aktualizace názvu nebo domény vlákna."""
    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        doc = fs_get_doc("omnis_sessions", thread_id)
        if not doc:
            raise HTTPException(status_code=404, detail=f"Vlákno {thread_id} nebylo nalezeno.")
        if doc.get("user_id") != str(current_user.id) and current_user.role != "ADMIN_OPERATOR":
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Přístup k vláknu zamítnut.")
        if req.title is not None:
            doc["title"] = req.title
        if req.ontology_domain is not None:
            doc["ontology_domain"] = req.ontology_domain
        doc["updated_at"] = datetime.now(timezone.utc).isoformat()
        fs_set_doc("omnis_sessions", thread_id, doc, merge=True)
        return _fs_thread_to_response(doc)

    await set_pg_rls_context(db, str(current_user.id), current_user.role)
    stmt = (
        select(Conversation)
        .options(selectinload(Conversation.messages))
        .where(Conversation.id == thread_id)
    )
    result = await db.execute(stmt)
    conv = result.scalar_one_or_none()
    if not conv:
        raise HTTPException(status_code=404, detail=f"Vlákno {thread_id} nebylo nalezeno.")
    if conv.user_id != current_user.id and current_user.role != "ADMIN_OPERATOR":
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Přístup k vláknu zamítnut.")

    if req.title is not None:
        conv.title = req.title
    if req.ontology_domain is not None:
        conv.ontology_domain = req.ontology_domain
    conv.updated_at = datetime.now(timezone.utc)

    db.add(conv)
    try:
        await db.commit()
    except Exception:
        await db.rollback()
        raise

    return ThreadDetailResponse(
        id=str(conv.id),
        title=conv.title or "Bez názvu",
        ontology_domain=conv.ontology_domain or "SYSTEMS_INTELLIGENCE",
        messages=[
            MessageSchema(
                id=str(m.id),
                conversation_id=str(m.conversation_id),
                role=m.role,
                content=m.content,
                cognitive_thoughts=m.cognitive_thoughts,
                follow_up_questions=m.follow_up_questions,
                created_at=m.created_at,
            )
            for m in (conv.messages or [])
        ],
        created_at=conv.created_at,
        updated_at=conv.updated_at,
    )


@thread_router.delete("/{thread_id}")
async def delete_thread(
    thread_id: str,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
):
    """Smazání vlákna a všech přidružených zpráv."""
    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError("Mock session není v produkčním prostředí povolena.")
        doc = fs_get_doc("omnis_sessions", thread_id)
        if not doc:
            raise HTTPException(status_code=404, detail=f"Vlákno {thread_id} nebylo nalezeno.")
        if doc.get("user_id") != str(current_user.id) and current_user.role != "ADMIN_OPERATOR":
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Přístup k vláknu zamítnut.")
        fs_delete_doc("omnis_sessions", thread_id)
        return {"status": "success", "message": f"Vlákno {thread_id} bylo úspěšně smazáno.", "thread_id": thread_id}

    await set_pg_rls_context(db, str(current_user.id), current_user.role)
    stmt = select(Conversation).where(Conversation.id == thread_id)
    result = await db.execute(stmt)
    conv = result.scalar_one_or_none()
    if not conv:
        raise HTTPException(status_code=404, detail=f"Vlákno {thread_id} nebylo nalezeno.")
    if conv.user_id != current_user.id and current_user.role != "ADMIN_OPERATOR":
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Přístup k vláknu zamítnut.")

    await db.execute(sql_delete(Message).where(Message.conversation_id == thread_id))
    await db.delete(conv)
    try:
        await db.commit()
    except Exception:
        await db.rollback()
        raise

    return {"status": "success", "message": f"Vlákno {thread_id} bylo úspěšně smazáno.", "thread_id": thread_id}


async def _initialize_runtime_state(application: FastAPI) -> None:
    """
    [FIX-05] Deterministická synchronní await inicializace DB, Alembic migrací a Vaultu před yield.
    Při selhání v produkci okamžitě ukončí start aplikace (fail-closed).
    """
    from backend.vault_config_service import seed_defaults_and_reload_vault

    application.state.ready = False
    application.state.db_initialized = False
    application.state.migrations_applied = False
    application.state.vault_loaded = False

    await init_db()
    application.state.db_initialized = True
    application.state.migrations_applied = True

    if db_module.async_session_factory is None:
        raise RuntimeError("CRITICAL: async_session_factory is not initialized.")

    async with db_module.async_session_factory() as session:
        await seed_defaults_and_reload_vault(session)
    application.state.vault_loaded = True
    application.state.ready = True
    logger.info("O.M.N.I.S. DB, Alembic migrations, and encrypted Vault initialized deterministically.")


@asynccontextmanager
async def lifespan(application: FastAPI) -> AsyncGenerator[None, None]:
    """Startup and shutdown lifecycle handler (Fail-Closed in Production)."""
    from backend.graph.csr_engine import get_age_graph_repository

    logger.info("Starting O.M.N.I.S. backend (PostgreSQL 17 + Apache AGE + pgvector)...")
    settings = get_settings()
    settings.validate_production_secrets()

    try:
        await _initialize_runtime_state(application)
    except Exception as startup_err:
        application.state.ready = False
        if settings.is_production:
            logger.critical("CRITICAL STARTUP FAILURE in production: %s", startup_err)
            raise
        logger.warning("Non-production startup warning during runtime initialization: %s", startup_err)

    age_repo = get_age_graph_repository()
    db_url = db_module.DATABASE_URL
    if db_url and db_url.startswith(("postgresql://", "postgresql+asyncpg://", "postgres://")):
        await age_repo.start_invalidation_listener(db_url)

    try:
        yield
    finally:
        application.state.ready = False
        await age_repo.stop_listener()
        logger.info("Shutting down O.M.N.I.S. backend.")


app = FastAPI(
    title="OMNIS by Suseto — Cognitive Architecture API",
    description="OMNIS by Suseto (O.M.N.I.S. APEX v4.5.0-GA) - Sovereign PostgreSQL 17 & Impact Matrix Backend",
    version="4.5.0",
    lifespan=lifespan,
)

# [FIX-03] Uzavření CORS na explicitní ALLOWED_ORIGINS bez wildcard regexů a bez allow_credentials
_startup_settings = OmnisSettings()
app.add_middleware(
    CORSMiddleware,
    allow_origins=_startup_settings.allowed_origins_list(),
    allow_origin_regex=_startup_settings.allowed_origin_regex_or_none(),
    allow_credentials=False,
    allow_methods=["GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"],
    allow_headers=[
        "Authorization",
        "Content-Type",
        "Accept",
        "X-Requested-With",
        "X-Omnis-Client-Version",
        "X-Omnis-Bootstrap-Token",
        "X-Sync-Api-Key",
        "X-OMNIS-API-KEY",
    ],
    expose_headers=[
        "X-Config-Version",
        "X-RateLimit-Limit",
        "X-RateLimit-Remaining",
        "Retry-After",
    ],
)


_HEALTH_EXEMPT_PATHS = {"/livez", "/readyz", "/health", "/healthz", "/api/health", "/api/health-check"}
_LOOPBACK_HOSTS = {"127.0.0.1", "localhost", "::1"}
_DEV_LOOPBACK_HOSTS = _LOOPBACK_HOSTS | {"testclient"}
_NO_STORE_PREFIXES = ("/api/auth/", "/api/admin/", "/api/v1/admin/", "/api/user/")


@app.middleware("http")
async def enforce_https_in_production(request: Request, call_next):
    """Rejects plain HTTP traffic in production (exempting internal health probes & loopback)."""
    if is_production_env() and request.url.path not in _HEALTH_EXEMPT_PATHS:
        client_host = (request.client.host if request.client else "").strip().lower()
        allowed_loopback = _LOOPBACK_HOSTS if is_production_env() else _DEV_LOOPBACK_HOSTS
        if client_host not in allowed_loopback:
            proto_raw = request.headers.get("x-forwarded-proto") or request.url.scheme or ""
            scheme = proto_raw.split(",")[0].strip().lower()
            if scheme != "https":
                return JSONResponse(
                    status_code=status.HTTP_403_FORBIDDEN,
                    content={"status": "error", "detail": "HTTPS is required in production."},
                )
    return await call_next(request)


@app.middleware("http")
async def add_owasp_security_headers(request: Request, call_next):
    """Enforces strict OWASP security headers across all API responses."""
    response = await call_next(request)
    response.headers["Content-Security-Policy"] = "default-src 'none'; frame-ancestors 'none'"
    response.headers["X-Content-Type-Options"] = "nosniff"
    response.headers["X-Frame-Options"] = "DENY"
    response.headers["X-XSS-Protection"] = "1; mode=block"
    response.headers["Referrer-Policy"] = "no-referrer"
    # HSTS (Strict-Transport-Security) je nastaveno výhradně v Caddyfile na TLS terminaci (M-12).
    response.headers["Permissions-Policy"] = "camera=(), microphone=(), geolocation=(), payment=()"
    response.headers["Cross-Origin-Resource-Policy"] = "same-origin"
    response.headers["Cross-Origin-Opener-Policy"] = "same-origin"
    if request.url.path.startswith(_NO_STORE_PREFIXES):
        response.headers["Cache-Control"] = "no-store, max-age=0"
        response.headers["Pragma"] = "no-cache"
    return response


@app.middleware("http")
async def structured_request_observability_middleware(request: Request, call_next):
    """
    Strukturované provozní logování každého HTTP požadavku bez tajemství a bez surového textu promptu.
    Připojuje X-Request-ID pro jednoznačné trasování incidentů.
    """
    req_id = (request.headers.get("X-Request-ID") or "").strip()[:64] or str(uuid.uuid4())
    request.state.request_id = req_id
    started = time.monotonic()
    status_code = 500
    try:
        response = await call_next(request)
        status_code = response.status_code
        response.headers["X-Request-ID"] = req_id
        return response
    finally:
        latency_ms = round((time.monotonic() - started) * 1000.0, 2)
        obs = getattr(request.state, "omnis_obs", None) or {}
        event = {
            "event": "http_request",
            "request_id": req_id,
            "method": request.method,
            "route": request.url.path,
            "status_code": status_code,
            "latency_ms": latency_ms,
            "provider": obs.get("provider"),
            "model_id": obs.get("model_id"),
            "fallback_count": obs.get("fallback_count", 0),
            "analytics_status": obs.get("analytics_status", "OK" if status_code < 500 else "DEGRADED"),
            "meta_leak_blocked": bool(obs.get("meta_leak_blocked", False)),
        }
        logger.info(json.dumps(event, ensure_ascii=False))


@app.exception_handler(DatabaseUnavailableError)
async def database_unavailable_exception_handler(request: Request, exc: DatabaseUnavailableError):
    """[FIX-01] Převádí nedostupnou produkční DB na deterministický HTTP 503 Service Unavailable."""
    logger.error("CRITICAL: Production database unavailable: %s", exc)
    return JSONResponse(
        status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
        content={
            "status": "error",
            "type": "DatabaseUnavailableError",
            "detail": "Database service is temporarily unavailable.",
        },
    )


@app.exception_handler(SQLAlchemyError)
async def sqlalchemy_exception_handler(request: Request, exc: SQLAlchemyError):
    """Intercepts and gracefully sanitizes database-level exceptions globally."""
    req_id = request.headers.get("X-Request-ID") or str(uuid.uuid4())
    logger.exception("CRITICAL: Database exception intercepted (request_id=%s): %s", req_id, exc)
    return JSONResponse(
        status_code=500,
        content={
            "status": "error",
            "error_code": "DATABASE_ERROR",
            "type": "DatabaseOperationalFailure",
            "user_message": "Služba databáze narazila na dočasnou chybu. Zkuste to prosím znovu.",
            "message": "A critical storage plane or relational integrity constraint error occurred within O.M.N.I.S.",
            "request_id": req_id,
        },
        headers={"X-Request-ID": req_id},
    )


@app.exception_handler(Exception)
async def global_unhandled_exception_handler(request: Request, exc: Exception):
    """Centrální záchytný handler nečekaných výjimek bez úniku stack trace ani PII/tajemství."""
    req_id = request.headers.get("X-Request-ID") or str(uuid.uuid4())
    logger.error(
        "Unhandled API exception on %s %s (request_id=%s): %s",
        request.method,
        request.url.path,
        req_id,
        type(exc).__name__,
    )
    return JSONResponse(
        status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
        content={
            "status": "error",
            "error_code": "INTERNAL_ERROR",
            "user_message": "Na serveru došlo k neočekávané chybě. Zkuste to prosím znovu.",
            "request_id": req_id,
        },
        headers={"X-Request-ID": req_id},
    )


# ==========================================================
# [FIX-06] Liveness (/livez) & Readiness (/readyz) Probes
# ==========================================================

@app.get("/livez", tags=["System"])
async def liveness_probe():
    """Liveness sonda: vrací 200 OK, pokud běží ASGI proces."""
    return {
        "status": "alive",
        "service": "OMNIS by Suseto",
        "version": "4.5.0",
    }


@app.get("/readyz", tags=["System"])
async def readiness_probe(request: Request):
    """
    Readiness sonda: ověřuje živé DB spojení (SELECT 1), dokončenou inicializaci Vaultu,
    stav Alembic migrací a vylučuje mock režim. Při jakékoliv odchylce vrací HTTP 503.
    """
    reasons: List[str] = []

    if not getattr(request.app.state, "ready", False):
        reasons.append("app_not_ready")
    if not getattr(request.app.state, "vault_loaded", False):
        reasons.append("vault_not_loaded")
    if not getattr(request.app.state, "migrations_applied", False):
        reasons.append("migrations_not_applied")

    if (
        db_module.engine is None
        or db_module.async_session_factory is None
        or isinstance(db_module.async_session_factory, db_module._NullSessionFactory)
    ):
        reasons.append("database_mock_or_unconfigured")
    else:
        try:
            async with db_module.async_session_factory() as session:
                await session.execute(text("SELECT 1"))
        except Exception as exc:
            logger.warning("Readiness DB probe failed: %s", exc)
            reasons.append("database_query_failed")

    if reasons:
        return JSONResponse(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            content={
                "status": "not_ready",
                "reasons": reasons,
                "service": "OMNIS by Suseto",
            },
        )

    return {
        "status": "ready",
        "service": "OMNIS by Suseto",
        "version": "4.5.0",
        "database": "connected",
        "vault": "loaded",
        "migrations": "applied",
    }


app.include_router(system_router)
app.include_router(cognitive_router)
app.include_router(engine_router)
app.include_router(autopoiesis_router)
app.include_router(memory_router)
app.include_router(epistemic_router)
app.include_router(multi_agent_router)
app.include_router(phase4_router)
app.include_router(dashboard_router)
app.include_router(dev_router)
app.include_router(auth_router)
app.include_router(user_router)
app.include_router(thread_router)
app.include_router(admin_router)
app.include_router(admin_users_router)
app.include_router(sync_router)
app.include_router(audit_router)
app.include_router(akge_router)
app.include_router(apex_router)
app.include_router(inference_router)
app.include_router(omnis_v3_router)
app.include_router(remote_config_router)

# ==========================================================
# Matematický & Topologický Rámec (FÁZE 12)
# ==========================================================
topology_router = APIRouter(prefix="/api/topology", tags=["Topological & Stability Metrics"])


@topology_router.get("/metrics")
async def get_topology_metrics(
    v: int = 8,
    e: int = 28,
    f: int = 0,
    _current_user: User = Depends(get_current_user),
):
    """Vrací Eulerovu charakteristiku a Bettiho čísla kognitivního prostoru (χ = β₀ − β₁ + β₂)."""
    try:
        from backend.topology import calculate_euler_characteristic, calculate_betti_numbers

        chi = calculate_euler_characteristic(v, e, f)
        betti = calculate_betti_numbers(v, e, f)
        return {
            "status": "success",
            "euler_characteristic_chi": chi,
            "euler_chi": betti.get("euler_chi", chi),
            "beta_0": betti.get("beta0", 1),
            "beta_1": betti.get("beta1", 0),
            "beta_2": betti.get("beta2", 0),
            "betti_numbers": betti,
        }
    except Exception as exc:
        logger.warning("Topology metrics calculation error: %s", exc)
        return {"status": "error", "detail": "Výpočet topologických metrik selhal."}


class CascadeRiskRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    domains_status: Dict[str, str] = Field(default_factory=dict)

    @field_validator("domains_status")
    @classmethod
    def _validate_domains_status(cls, raw: Dict[str, str]) -> Dict[str, str]:
        if len(raw) > 16:
            raise ValueError("Maximálně 16 domén je povoleno.")
        allowed_statuses = {"STABLE", "HEALTHY", "OK", "DEGRADED", "STRESSED", "FAILED"}
        cleaned: Dict[str, str] = {}
        for k, v in raw.items():
            key = str(k).strip().upper()
            val = str(v).strip().upper()
            if not key or len(key) > 32 or not key.replace("_", "").isalnum():
                raise ValueError(f"Neplatný identifikátor domény: {k}")
            if val not in allowed_statuses:
                raise ValueError(f"Nepovolený stav domény '{k}': {v}")
            cleaned[key] = val
        return cleaned


@topology_router.post("/cascade-risk")
async def evaluate_cascade_risk(
    payload: CascadeRiskRequest,
    _current_user: User = Depends(get_current_user),
):
    """Vyhodnotí perkolační kaskádové riziko napříč doménami."""
    try:
        from backend.percolation import eval_cascade_risk

        cascade_status = eval_cascade_risk(payload.domains_status)
        return {"status": "success", "cascade_status": cascade_status}
    except Exception as exc:
        logger.warning("Cascade risk evaluation error: %s", exc)
        return {"status": "error", "detail": "Vyhodnocení kaskádového rizika selhalo."}


@topology_router.get("/token-budget")
async def get_token_budget_recommendation(
    sigma: float = 0.15,
    _current_user: User = Depends(get_current_user),
):
    """Vrátí adaptivní alokaci tokenů na základě systémového pnutí sigma."""
    try:
        from backend.token_manager import calculate_token_budget

        budget = calculate_token_budget(sigma)
        return {"status": "success", "sigma": sigma, "budget": budget}
    except Exception as exc:
        logger.warning("Token budget calculation error: %s", exc)
        return {"status": "error", "detail": "Výpočet tokenového rozpočtu selhal."}


app.include_router(topology_router)


@app.post("/api/v1/inference/cascade", tags=["LLM Cascade"])
async def run_unified_llm_cascade(
    req: CascadeInferenceRequest,
    request: Request,
    response: Response,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
):
    """[FIX-04] Jednotná LLM brána se striktní Pydantic v2 validací, whitelistováním modelů, rate limitem, kvótou a timeoutem."""
    import inspect
    from backend.app.llm_cascade import get_llm_cascade
    from backend.gateway import GatekeeperChainException, GatekeeperG1G6
    from backend.vault_config_service import resolve_execution_preferences

    effective_model, effective_slot = await resolve_execution_preferences(
        user=current_user,
        requested_model=req.model,
        requested_key_slot=req.key_slot,
        db=db,
    )
    raw_messages = list(req.to_messages())
    messages: List[Dict[str, str]] = []
    input_redacted = False
    for msg in raw_messages:
        if msg.get("role") == "system":
            messages.append(msg)
            continue
        try:
            gk_in = GatekeeperG1G6.validate_and_sanitize(
                query=str(msg.get("content") or ""),
                strict_tensor_gates=False,
            )
            input_redacted = input_redacted or bool(getattr(gk_in, "redacted", False))
            messages.append({"role": msg["role"], "content": gk_in.sanitized_query})
        except GatekeeperChainException as exc:
            return JSONResponse(
                status_code=status.HTTP_422_UNPROCESSABLE_ENTITY,
                content={
                    "error_code": f"GATEKEEPER_{exc.gate_id}_BLOCKED",
                    "gate_id": exc.gate_id,
                    "gate_stage": "INPUT",
                    "message": exc.reason,
                    "user_message": "Požadavek nebylo možné z bezpečnostních důvodů zpracovat.",
                },
            )
    if not any(m.get("role") == "system" for m in messages):
        try:
            from backend.vault_config_service import get_active_prompt_policy

            exp_mode = str(req.experience_mode or "STANDARD").strip().upper()
            policy_key = "master_system_prompt" if exp_mode in ("EXPERT", "PRO", "DEEP") else "standard_chat_prompt"
            policy = await get_active_prompt_policy(policy_key, db)
            sys_text = str((policy or {}).get("content_text") or "").strip()
            if sys_text:
                messages.insert(0, {"role": "system", "content": sys_text})
        except Exception as exc:
            logger.warning("Prompt policy lookup degraded cleanly on /inference/cascade: %s", exc)
    est_in = estimate_messages_tokens(messages)
    persistent_headers: Dict[str, str] = {}
    if not is_mock_session(db):
        from backend.models_iam import UserQuotaPolicy
        from backend.security.rate_limit_guard import check_and_consume_persistent_quota

        policy = (
            await db.execute(select(UserQuotaPolicy).where(UserQuotaPolicy.user_id == str(current_user.id)))
        ).scalar_one_or_none()
        if policy is not None:
            now_utc = datetime.now(timezone.utc)
            p_exp = policy.boost_expires_at
            if p_exp is not None and p_exp.tzinfo is None:
                p_exp = p_exp.replace(tzinfo=timezone.utc)
            if p_exp is None or p_exp > now_utc:
                if policy.max_payload_bytes is not None:
                    payload_bytes = len(json.dumps(raw_messages, ensure_ascii=False).encode("utf-8"))
                    if payload_bytes > int(policy.max_payload_bytes):
                        raise HTTPException(
                            status_code=status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
                            detail=f"Velikost payloadu ({payload_bytes} B) překračuje per-user limit {policy.max_payload_bytes} B.",
                        )
                if policy.allowed_models_json and effective_model:
                    allowed_lower = {str(m).strip().lower() for m in policy.allowed_models_json if str(m).strip()}
                    if effective_model.strip().lower() not in allowed_lower:
                        raise HTTPException(
                            status_code=status.HTTP_403_FORBIDDEN,
                            detail=f"Model '{effective_model}' není v per-user povoleném seznamu modelů.",
                        )

    ticket = await rate_limiter.check_and_reserve(
        request=request,
        user=current_user,
        estimated_input_tokens=est_in,
        scope="inference",
        db=db,
    )
    if not is_mock_session(db):
        from backend.security.rate_limit_guard import check_and_consume_persistent_quota

        persistent_res = await check_and_consume_persistent_quota(
            db,
            user_id=str(current_user.id),
            role=current_user.role,
            estimated_tokens=est_in,
        )
        persistent_headers = dict(persistent_res.get("headers") or {})

    response.headers["X-RateLimit-Limit"] = persistent_headers.get("X-RateLimit-Limit", str(ticket.limit))
    response.headers["X-RateLimit-Remaining"] = persistent_headers.get("X-RateLimit-Remaining", str(ticket.remaining))
    if "Retry-After" in persistent_headers:
        response.headers["Retry-After"] = persistent_headers["Retry-After"]
    if "X-Omnis-Retry-Scope" in persistent_headers:
        response.headers["X-Omnis-Retry-Scope"] = persistent_headers["X-Omnis-Retry-Scope"]

    import time as _time
    timeout_s = min(45.0, float(get_inference_timeout_seconds()))
    deadline_monotonic = _time.monotonic() + timeout_s

    cascade = get_llm_cascade()
    gen_fn = cascade.generate_completion
    gen_params = inspect.signature(gen_fn).parameters
    gen_kwargs = {"override_mode": req.mode}
    if "preferred_model" in gen_params or any(p.kind == inspect.Parameter.VAR_KEYWORD for p in gen_params.values()):
        gen_kwargs["preferred_model"] = effective_model
    if "preferred_key_slot" in gen_params or any(p.kind == inspect.Parameter.VAR_KEYWORD for p in gen_params.values()):
        gen_kwargs["preferred_key_slot"] = effective_slot
    if "deadline_monotonic" in gen_params or any(p.kind == inspect.Parameter.VAR_KEYWORD for p in gen_params.values()):
        gen_kwargs["deadline_monotonic"] = deadline_monotonic

    result = await run_with_timeout(
        gen_fn(messages, **gen_kwargs),
        timeout_seconds=timeout_s,
        operation_name="llm_cascade",
    )
    is_dict = isinstance(result, dict)
    is_fallback = is_dict and result.get("status") == "fallback"
    completion_text = str(result.get("content") or "") if is_dict else ""
    output_redacted = False
    if is_dict and not is_fallback and completion_text.strip():
        try:
            gk_out = GatekeeperG1G6.validate_and_sanitize(
                query=completion_text,
                strict_tensor_gates=False,
            )
            completion_text = gk_out.sanitized_query or completion_text
            output_redacted = bool(getattr(gk_out, "redacted", False))
            result["content"] = completion_text
            result["gatekeeper_redacted"] = input_redacted or output_redacted
        except GatekeeperChainException as exc:
            return JSONResponse(
                status_code=status.HTTP_422_UNPROCESSABLE_ENTITY,
                content={
                    "error_code": f"GATEKEEPER_OUTPUT_{exc.gate_id}_BLOCKED",
                    "gate_id": exc.gate_id,
                    "gate_stage": "OUTPUT",
                    "message": exc.reason,
                    "user_message": "Vygenerovanou odpověď nebylo možné zobrazit z bezpečnostních důvodů.",
                },
                headers={
                    "X-RateLimit-Limit": str(ticket.limit),
                    "X-RateLimit-Remaining": str(ticket.remaining),
                },
            )
    attempts = result.get("attempts") if is_dict else None
    request.state.omnis_obs = {
        "provider": result.get("provider") if is_dict else None,
        "model_id": effective_model or (result.get("model_used") if is_dict else None),
        "fallback_count": max(0, len(attempts) - 1) if isinstance(attempts, list) else int((result.get("fallback_count") if is_dict else 0) or 0),
        "analytics_status": "DEGRADED" if is_fallback else "OK",
        "meta_leak_blocked": bool(result.get("meta_leak_blocked", False)) if is_dict else False,
    }
    if not is_fallback:
        await rate_limiter.record_usage_and_audit(
            user=current_user,
            db=db,
            endpoint="/api/v1/inference/cascade",
            model_used=effective_model or str((result or {}).get("model_used") or (result or {}).get("provider") or req.mode or "cascade"),
            prompt_tokens=est_in,
            completion_tokens=estimate_tokens(completion_text),
        )
    if is_dict:
        try:
            from backend.remote_config_router import _sync_cascade_telemetry

            await _sync_cascade_telemetry(db, result)
        except Exception as sync_exc:
            logger.debug("Telemetry sync skipped on /inference/cascade: %s", sync_exc)
        result["local_quota"] = rate_limiter.local_quota_snapshot(current_user)
        result["infra_readiness"] = {
            "ready": bool(getattr(request.app.state, "ready", False)),
            "database": bool(getattr(request.app.state, "db_initialized", False)),
            "vault": bool(getattr(request.app.state, "vault_loaded", False)),
            "migrations": bool(getattr(request.app.state, "migrations_applied", False)),
        }
        if is_fallback:
            error_code = str(result.get("error_code") or "PROVIDERS_UNAVAILABLE")
            if error_code == "RATE_LIMITED":
                http_status = status.HTTP_429_TOO_MANY_REQUESTS
            elif error_code == "DEADLINE_EXCEEDED":
                http_status = status.HTTP_504_GATEWAY_TIMEOUT
            else:
                http_status = status.HTTP_503_SERVICE_UNAVAILABLE
            resp_headers = {
                "X-RateLimit-Limit": str(ticket.limit),
                "X-RateLimit-Remaining": str(ticket.remaining),
            }
            retry_after_val = result.get("retry_after_seconds")
            if retry_after_val is not None:
                try:
                    retry_int = int(max(1, round(float(retry_after_val))))
                    if retry_int > 0:
                        resp_headers["Retry-After"] = str(retry_int)
                except (TypeError, ValueError):
                    pass
            retry_scope_val = result.get("retry_scope")
            if retry_scope_val:
                resp_headers["X-Omnis-Retry-Scope"] = str(retry_scope_val)
            return JSONResponse(status_code=http_status, content=result, headers=resp_headers)
    return result


@app.get("/api/v1/inference/cascade/status", tags=["LLM Cascade"])
async def get_llm_cascade_status(
    _current_user: User = Depends(get_current_user),
):
    """Vrací aktuální stav Circuit Breakerů serverové LLM kaskády."""
    from backend.app.llm_cascade import get_llm_cascade

    return get_llm_cascade().get_breaker_status()


@app.get("/download/apk", tags=["System"])
async def download_apk(
    _current_user: User = Depends(get_current_user),
):
    """Endpoint pro stažení podepsaného APK balíčku (v produkci vyžaduje auth a blokuje debug APK)."""
    candidates = [
        os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "Omnis-install.apk")),
        os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "public", "Omnis-install.apk")),
    ]
    if not is_production_env():
        candidates.append(
            os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "app", "build", "outputs", "apk", "debug", "app-debug.apk"))
        )
    for candidate in candidates:
        if os.path.isfile(candidate):
            return FileResponse(
                candidate,
                media_type="application/vnd.android.package-archive",
                filename="Omnis-install.apk",
            )
    return JSONResponse(status_code=404, content={"error": "APK soubor nebyl nalezen."})


# Preserve FastAPI's included router metadata and dependency_overrides_provider=app on all APIRoutes.
