import json
import asyncio
import logging
import uuid
from datetime import datetime, timezone
from typing import Optional, List, Tuple
from fastapi import APIRouter, BackgroundTasks, Depends, HTTPException, Request, Response
from fastapi.responses import StreamingResponse
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from backend.auth_router import get_current_user
import backend.database as db_module
from backend.database import get_db, project_embedding_to_64d, set_pg_rls_context
from backend.gateway import GatekeeperChainException, GatekeeperG1G6
from backend.gemini_service import cognitive_service
from backend.models import Conversation, Message, ImpactMatrixMetric, VectorMemory, User
from backend.schemas import (
    QueryRequest,
    QueryResponse,
    ImpactMatrixScores,
    ConsequenceForensicsSchema,
    CognitiveNodeMetricsSchema,
    TokenUsageStats,
    AdversarialReviewRequest,
    AdversarialReviewResponse,
)
from backend.memory import background_record_vector_memory
from backend.security.rate_limit_guard import (
    ALLOWED_VISION_MIMES,
    estimate_tokens,
    get_inference_timeout_seconds,
    rate_limiter,
    run_with_timeout,
    validate_and_decode_base64_payload,
)
from sqlalchemy import text

logger = logging.getLogger("omnis.api")
cognitive_router = APIRouter(prefix="/api", tags=["Cognitive Query"])

_ALLOWED_ATTACHMENT_MIMES: Tuple[str, ...] = ALLOWED_VISION_MIMES + ("application/pdf",)

_UNSAFE_CACHE_MARKERS: Tuple[str, ...] = (
    "[pohotovostní režim]",
    "o.m.n.i.s. systémové hlášení",
    "zero-simulation policy",
    "http 429",
    "http 500",
    "http 502",
    "http 503",
    "http 504",
    "rate limit",
    "kritické selhání",
    "ai služba momentálně",
    "ai služba je momentálně",
    "ai služba je dočasně",
    "ai služba není na serveru",
    "ai službu se momentálně",
    "přístup k ai poskytovateli",
    "poskytovatel dočasně omezil",
    "poskytovatelé ai jsou dočasně",
    "služba je momentálně",
    "služba je dočasně",
    "zpracování dotazu trvalo příliš dlouho",
    "odpověď trvala déle než obvykle",
    "tento požadavek nebylo možné",
    "vygenerovanou odpověď nebylo možné",
    "platnost vašeho přihlášení vypršela",
    "explicit grounded refusal",
    "vstup zablokován",
    "refused_g",
)


def _is_cacheable_response(answer: Optional[str], composite_score: Optional[float] = None) -> bool:
    """Zabrání uložení nebo přehrání chybové, prázdné nebo fallbackové odpovědi v pgvector cache."""
    text_val = (answer or "").strip()
    if len(text_val) < 8:
        return False
    if composite_score is not None and float(composite_score) <= 0.0:
        return False
    lowered = text_val.lower()
    return not any(marker in lowered for marker in _UNSAFE_CACHE_MARKERS)


def _validate_image_attachment(
    image_data: Optional[str],
    image_mime: Optional[str],
) -> Tuple[Optional[str], Optional[str]]:
    if not image_data:
        return None, None
    clean_b64, _decoded_bytes, normalized_mime = validate_and_decode_base64_payload(
        image_data,
        image_mime or "image/jpeg",
        _ALLOWED_ATTACHMENT_MIMES,
    )
    return clean_b64, normalized_mime

def _is_sqlite_session(db: AsyncSession) -> bool:
    bind = getattr(db, "bind", None)
    dialect_name = getattr(getattr(bind, "dialect", None), "name", "")
    if dialect_name:
        return dialect_name == "sqlite"
    if db_module.engine is not None:
        return db_module.engine.dialect.name == "sqlite"
    return False


async def hybrid_retrieve_memories(
    db: AsyncSession,
    query_text: str,
    query_vec: List[float],
    top_k: int = 3,
    rrf_k: int = 60,
    user_id: Optional[str] = None,
) -> List[str]:
    """
    Hybrid Epistemic Retrieval combining Dense Semantic Search (HNSW pgvector 64D)
    and Sparse Keyword Search (PostgreSQL GIN tsvector) using Reciprocal Rank Fusion (RRF).
    """
    scores: dict[str, float] = {}
    query_vec_64 = project_embedding_to_64d(query_vec)

    # 1. Dense Semantic Search (pgvector 64D HNSW)
    if not _is_sqlite_session(db):
        try:
            dense_stmt = select(VectorMemory.content)
            if user_id:
                dense_stmt = dense_stmt.join(
                    Conversation, VectorMemory.conversation_id == Conversation.id
                ).filter(Conversation.user_id == user_id)
            dense_stmt = (
                dense_stmt
                .filter(VectorMemory.memory_type != "semantic_cache")
                .filter(VectorMemory.embedding_64.isnot(None))
                .order_by(VectorMemory.embedding_64.cosine_distance(query_vec_64))
                .limit(5)
            )
            dense_res = await db.execute(dense_stmt)
            dense_rows = [r[0] for r in dense_res.all()]
            for rank, content in enumerate(dense_rows):
                scores[content] = scores.get(content, 0.0) + (1.0 / (rrf_k + rank))
        except Exception as d_err:
            logger.debug(f"Dense vector retrieval notice: {d_err}")

    # 2. Sparse Keyword Search (tsvector full-text)
    try:
        sparse_stmt = select(VectorMemory.content)
        if user_id:
            sparse_stmt = sparse_stmt.join(
                Conversation, VectorMemory.conversation_id == Conversation.id
            ).filter(Conversation.user_id == user_id)
        sparse_stmt = (
            sparse_stmt
            .filter(VectorMemory.memory_type != "semantic_cache")
            .filter(text("to_tsvector('simple', content) @@ plainto_tsquery('simple', :q)"))
            .params(q=query_text)
            .limit(5)
        )
        sparse_res = await db.execute(sparse_stmt)
        sparse_rows = [r[0] for r in sparse_res.all()]
        for rank, content in enumerate(sparse_rows):
            scores[content] = scores.get(content, 0.0) + (1.0 / (rrf_k + rank))
    except Exception as s_err:
        logger.debug(f"Sparse keyword retrieval notice: {s_err}")

    # Sort candidates by combined RRF score
    sorted_candidates = sorted(scores.keys(), key=lambda c: scores[c], reverse=True)
    return sorted_candidates[:top_k]

def calculate_cognitive_node_metrics(text: str) -> CognitiveNodeMetricsSchema:
    if not text:
        return CognitiveNodeMetricsSchema()
    words = text.split()
    unique_words = set(w.lower() for w in words)
    lexical_diversity = len(unique_words) / len(words) if words else 0.5
    raw_entropy = round(0.05 + (1.0 - lexical_diversity) * 0.35, 2)
    homeostasis = round(max(90.0, min(99.9, 99.8 - raw_entropy * 12)), 1)
    tech_count = sum(1 for w in words if len(w) > 5 or any(c.isupper() for c in w))
    density = round(max(72.0, min(98.5, (tech_count / max(1, len(words))) * 100 + 42)), 1)
    branches = min(5, max(1, text.count("?") + text.count(":") + text.count("-")))
    return CognitiveNodeMetricsSchema(
        entity_density_pct=density,
        entropy_val=raw_entropy,
        homeostasis_pct=homeostasis,
        stochastic_branches=branches
    )

@cognitive_router.post("/query", response_model=QueryResponse)
async def process_user_query(
    request: QueryRequest,
    background_tasks: BackgroundTasks,
    http_request: Request,
    response: Response,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> QueryResponse:
    from backend.vault_config_service import resolve_execution_preferences

    effective_model, effective_slot = await resolve_execution_preferences(
        user=current_user,
        requested_model=request.model,
        requested_key_slot=request.key_slot,
        db=db,
    )
    clean_image_b64, clean_image_mime = _validate_image_attachment(request.image_data, request.image_mime)
    est_in = estimate_tokens(request.query) + (512 if clean_image_b64 else 0) + 128
    ticket = await rate_limiter.check_and_reserve(
        request=http_request,
        user=current_user,
        estimated_input_tokens=est_in,
        scope="inference",
    )
    response.headers["X-RateLimit-Limit"] = str(ticket.limit)
    response.headers["X-RateLimit-Remaining"] = str(ticket.remaining)

    await set_pg_rls_context(db, str(current_user.id), current_user.role)

    conv_id = request.conversation_id
    conversation: Optional[Conversation] = None

    if conv_id:
        conversation = await db.get(Conversation, conv_id)
        if conversation and conversation.user_id != current_user.id and current_user.role != "ADMIN_OPERATOR":
            raise HTTPException(status_code=403, detail="Přístup ke konverzaci odepřen.")

    try:
        if not conversation:
            title_snippet = request.query[:45].strip()
            conv_id = str(conv_id) if conv_id else str(uuid.uuid4())
            conversation = Conversation(
                id=conv_id,
                user_id=str(current_user.id),
                title=f"Analýza: {title_snippet}...",
                ontology_domain=request.ontology_domain,
                created_at=datetime.now(timezone.utc),
                updated_at=datetime.now(timezone.utc),
            )
            db.add(conversation)
            await db.commit()
        else:
            conv_id = str(conversation.id)
            conversation.updated_at = datetime.now(timezone.utc)
            db.add(conversation)
            await db.commit()
    except Exception:
        await db.rollback()
        raise

    await set_pg_rls_context(db, str(current_user.id), current_user.role)
    scoped_user_id = None if current_user.role == "ADMIN_OPERATOR" else str(current_user.id)
    context_memories: List[str] = []
    try:
        query_vec = await cognitive_service.generate_embedding(request.query)
        query_vec_64 = project_embedding_to_64d(query_vec)

        cached_record = None
        if not _is_sqlite_session(db):
            cache_stmt = select(VectorMemory)
            if scoped_user_id:
                cache_stmt = cache_stmt.join(
                    Conversation, VectorMemory.conversation_id == Conversation.id
                ).filter(Conversation.user_id == scoped_user_id)
            cache_stmt = (
                cache_stmt
                .filter(VectorMemory.memory_type == "semantic_cache")
                .filter(VectorMemory.embedding_64.isnot(None))
                .filter(VectorMemory.embedding_64.cosine_distance(query_vec_64) < 0.02)
                .order_by(VectorMemory.embedding_64.cosine_distance(query_vec_64))
                .limit(1)
            )
            cache_result = await db.execute(cache_stmt)
            cached_record = cache_result.scalar_one_or_none()

        if cached_record and cached_record.metadata_json:
            c_meta = cached_record.metadata_json
            cached_im = c_meta.get("impact_matrix", {}) or {}
            cached_score = float(cached_im.get("composite_score", 0.5) or 0.0)
            cached_mode = str(c_meta.get("experience_mode") or "STANDARD").strip().upper()
            req_mode = str(getattr(request, "experience_mode", None) or "STANDARD").strip().upper()
            if cached_mode == req_mode and _is_cacheable_response(c_meta.get("answer"), cached_score):
                logging.info("O.M.N.I.S. SEMANTIC CACHE HIT (query_id=%s)", conv_id)
                cached_thoughts = str(c_meta.get("cognitive_process", "") or "")
                now_dt = datetime.now(timezone.utc)
                im = cached_im
                cached_msg = Message(
                    id=str(uuid.uuid4()),
                    conversation_id=conv_id,
                    user_id=str(current_user.id),
                    thread_id=str(conv_id),
                    thread_title=conversation.title,
                    role="assistant",
                    content=c_meta["answer"],
                    cognitive_thoughts=cached_thoughts,
                    cognitive_process=cached_thoughts,
                follow_up_questions=c_meta.get("follow_up_questions", []),
                composite_score=float(im.get("composite_score", 0.5) or 0.5),
                domain=request.ontology_domain or "SYSTEMS_INTELLIGENCE",
                timestamp_ms=int(now_dt.timestamp() * 1000),
                created_at=now_dt,
                updated_at=now_dt,
            )
                db.add(cached_msg)
                try:
                    await db.commit()
                except Exception:
                    await db.rollback()
                    raise

                im_scores = ImpactMatrixScores(
                    sys=im.get("sys", 0.5), econ=im.get("econ", 0.5), psych=im.get("psych", 0.5),
                    eco=im.get("eco", 0.5), law=im.get("law", 0.5), sec=im.get("sec", 0.5),
                    phys=im.get("phys", 0.5), soc=im.get("soc", 0.5), composite_score=im.get("composite_score", 0.5),
                    reasoning=im.get("reasoning", "")
                )

                cf_dict = c_meta.get("consequence_forensics", {})
                cf_obj = None
                if cf_dict:
                    cf_obj = ConsequenceForensicsSchema(
                        horizon=cf_dict.get("horizon", "T+1"),
                        risk_index=cf_dict.get("risk_index", 0.1),
                        risk_level=cf_dict.get("risk_level", "SAFE"),
                        identified_vectors=cf_dict.get("identified_vectors", []),
                        t_plus_1_systemic_drift=cf_dict.get("t_plus_1_systemic_drift", ""),
                        thermodynamic_entropy_spike=cf_dict.get("thermodynamic_entropy_spike", "")
                    )

                return QueryResponse(
                    conversation_id=str(conv_id),
                    message_id=str(cached_msg.id),
                    answer=c_meta["answer"],
                    cognitive_process=cached_msg.cognitive_thoughts,
                    follow_up_questions=cached_msg.follow_up_questions,
                    impact_matrix=im_scores,
                    consequence_forensics=cf_obj,
                    cognitive_node_metrics=calculate_cognitive_node_metrics(c_meta["answer"]),
                    token_usage=TokenUsageStats(prompt_tokens=0, completion_tokens=0, total_tokens=0, cost_usd=0.0),
                    related_memories_count=1,
                    created_at=cached_msg.created_at
                )

        # Use Hybrid RAG Retrieval (Dense HNSW + Sparse tsvector) with RRF
        context_memories = await hybrid_retrieve_memories(
            db=db,
            query_text=request.query,
            query_vec=query_vec,
            top_k=3,
            user_id=scoped_user_id,
        )
    except Exception as exc:
        # PROČ: Chyba pgvector dotazu nesmí nechat PostgreSQL transakci ve stavu InFailedSqlTransaction.
        if not _is_sqlite_session(db):
            try:
                await db.rollback()
                await set_pg_rls_context(db, str(current_user.id), current_user.role)
            except Exception as rb_exc:
                logger.warning("Rollback po degradovaném pgvector vyhledávání selhal: %s", rb_exc)
        logger.warning("pgvector hybrid query degraded cleanly (fail-soft): %s", exc)

    import time as _time
    exp_mode = str(getattr(request, "experience_mode", None) or "STANDARD").strip().upper()
    is_expert = exp_mode in ("EXPERT", "PRO", "DEEP")
    timeout_s = min(45.0, float(get_inference_timeout_seconds()))
    deadline = _time.monotonic() + timeout_s

    answer, thoughts, follow_ups, impact_matrix, consequence_forensics, token_stats, adv_score, flagged_issues = await run_with_timeout(
        cognitive_service.process_query(
            query=request.query,
            ontology_domain=request.ontology_domain,
            context_memories=context_memories,
            enable_thinking=request.enable_thinking,
            history=request.history,
            image_data=clean_image_b64,
            image_mime=clean_image_mime,
            preferred_model=effective_model,
            preferred_slot=effective_slot,
            experience_mode=exp_mode,
            deadline_monotonic=deadline,
        ),
        timeout_seconds=timeout_s,
        operation_name="cognitive_query",
    )
    await rate_limiter.record_usage_and_audit(
        user=current_user,
        db=db,
        endpoint="/api/query",
        model_used=effective_model or "cognitive_service",
        prompt_tokens=est_in,
        completion_tokens=estimate_tokens(answer or ""),
    )
    await set_pg_rls_context(db, str(current_user.id), current_user.role)

    now_dt = datetime.now(timezone.utc)
    now_ms = int(now_dt.timestamp() * 1000)
    domain_val = request.ontology_domain or "SYSTEMS_INTELLIGENCE"

    user_msg = Message(
        id=str(uuid.uuid4()),
        conversation_id=str(conv_id),
        user_id=str(current_user.id),
        thread_id=str(conv_id),
        thread_title=conversation.title,
        role="user",
        content=request.query,
        domain=domain_val,
        timestamp_ms=now_ms,
        created_at=now_dt,
        updated_at=now_dt,
    )
    db.add(user_msg)

    asst_msg = Message(
        id=str(uuid.uuid4()),
        conversation_id=str(conv_id),
        user_id=str(current_user.id),
        thread_id=str(conv_id),
        thread_title=conversation.title,
        role="assistant",
        content=answer,
        cognitive_thoughts=thoughts,
        cognitive_process=thoughts or "",
        follow_up_questions=follow_ups,
        composite_score=float(getattr(impact_matrix, "composite_score", 0.0) or 0.0),
        domain=domain_val,
        timestamp_ms=now_ms,
        created_at=now_dt,
        updated_at=now_dt,
    )
    db.add(asst_msg)
    await db.flush()

    clean_scores = {
        "SYS": float(getattr(impact_matrix, "sys", 0.5) if getattr(impact_matrix, "sys", None) is not None else 0.5),
        "ECON": float(getattr(impact_matrix, "econ", 0.5) if getattr(impact_matrix, "econ", None) is not None else 0.5),
        "PSYCH": float(getattr(impact_matrix, "psych", 0.5) if getattr(impact_matrix, "psych", None) is not None else 0.5),
        "ECO": float(getattr(impact_matrix, "eco", 0.5) if getattr(impact_matrix, "eco", None) is not None else 0.5),
        "LAW": float(getattr(impact_matrix, "law", 0.5) if getattr(impact_matrix, "law", None) is not None else 0.5),
        "SEC": float(getattr(impact_matrix, "sec", 0.5) if getattr(impact_matrix, "sec", None) is not None else 0.5),
        "PHYS": float(getattr(impact_matrix, "phys", 0.5) if getattr(impact_matrix, "phys", None) is not None else 0.5),
        "SOC": float(getattr(impact_matrix, "soc", 0.5) if getattr(impact_matrix, "soc", None) is not None else 0.5),
    }
    sanitized_weights = {d: 0.125 for d in ("SYS", "ECON", "PSYCH", "ECO", "LAW", "SEC", "PHYS", "SOC")}
    try:
        validated_matrix = GatekeeperG1G6.validate_and_sanitize(
            query=request.query,
            domain_scores=clean_scores,
            domain_weights=request.domain_weights,
            strict_tensor_gates=is_expert,
        )
        clean_scores = validated_matrix.sanitized_domain_scores
        sanitized_weights = validated_matrix.sanitized_domain_weights
    except GatekeeperChainException as exc:
        if exc.gate_id in ("G1", "G2", "G3", "G4") or is_expert:
            raise HTTPException(
                status_code=exc.status_code,
                detail={"gate_id": exc.gate_id, "reason": exc.reason, "audit_hash": exc.audit_hash},
            ) from exc

    deep_dive_axes = [
        d for d in ("SYS", "ECON", "PSYCH", "ECO", "LAW", "SEC", "PHYS", "SOC")
        if sanitized_weights[d] >= 0.13 or clean_scores[d] < 0.40
    ]
    metric_record = ImpactMatrixMetric(
        id=str(uuid.uuid4()),
        message_id=str(asst_msg.id),
        conversation_id=str(conv_id),
        sys=clean_scores["SYS"], econ=clean_scores["ECON"], psych=clean_scores["PSYCH"],
        eco=clean_scores["ECO"], law=clean_scores["LAW"], sec=clean_scores["SEC"],
        phys=clean_scores["PHYS"], soc=clean_scores["SOC"],
        composite_score=impact_matrix.composite_score,
        dimension_weights=sanitized_weights,
        deep_dive_axes=deep_dive_axes,
        reasoning=impact_matrix.reasoning,
    )
    db.add(metric_record)

    try:
        await db.commit()
    except Exception as exc:
        await db.rollback()
        from backend.config import is_production_env
        if is_production_env():
            logger.error("CRITICAL: Chyba při zápisu konverzace do DB v produkci: %s", exc)
            raise HTTPException(status_code=500, detail="Uložení konverzace do databáze selhalo.") from exc
        logger.error("Chyba při zápisu konverzace do DB: %s. Odpověď přesto vracíme.", exc)

    consequence_forensics_dump = (
        consequence_forensics.model_dump()
        if hasattr(consequence_forensics, "model_dump")
        else (consequence_forensics or {})
    )
    if _is_cacheable_response(answer, getattr(impact_matrix, "composite_score", 0.0)):
        background_content = f"Dotaz: {request.query}\nOdpověď: {answer[:300]}"
        cache_meta = {
            "answer": answer, "cognitive_process": thoughts, "follow_up_questions": follow_ups,
            "impact_matrix": impact_matrix.model_dump() if impact_matrix else {},
            "consequence_forensics": consequence_forensics_dump,
            "experience_mode": exp_mode,
        }
        background_tasks.add_task(background_record_vector_memory, conversation_id=conv_id, content=request.query, memory_type="semantic_cache", metadata_json=cache_meta)
        background_tasks.add_task(background_record_vector_memory, conversation_id=conv_id, content=background_content, memory_type="semantic", metadata_json={"domain": request.ontology_domain, "composite_score": impact_matrix.composite_score})

    cog_metrics = calculate_cognitive_node_metrics(answer)

    return QueryResponse(
        conversation_id=str(conv_id), message_id=str(asst_msg.id), answer=answer, cognitive_process=thoughts,
        follow_up_questions=follow_ups, impact_matrix=impact_matrix, consequence_forensics=consequence_forensics,
        cognitive_node_metrics=cog_metrics,
        token_usage=token_stats, related_memories_count=len(context_memories), created_at=asst_msg.created_at,
        adversarial_score=adv_score, flagged_issues=flagged_issues
    )


@cognitive_router.post("/adversarial-review", response_model=AdversarialReviewResponse)
async def perform_adversarial_review(
    request: AdversarialReviewRequest,
    http_request: Request,
    response: Response,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> AdversarialReviewResponse:
    """
    Triggers an independent adversarial critique pass by a secondary model
    tasked with acting as a 'Skeptical Opponent' to evaluate primary reasoning.
    """
    est_in = estimate_tokens(request.answer) + estimate_tokens(request.query or "") + 128
    ticket = await rate_limiter.check_and_reserve(
        request=http_request,
        user=current_user,
        estimated_input_tokens=est_in,
        scope="inference",
    )
    response.headers["X-RateLimit-Limit"] = str(ticket.limit)
    response.headers["X-RateLimit-Remaining"] = str(ticket.remaining)

    vulnerabilities, critique_summary, adv_score, flagged_issues = await run_with_timeout(
        cognitive_service.run_adversarial_red_team(
            query=request.query,
            answer=request.answer,
            ontology_domain=request.ontology_domain,
            current_matrix={},
        ),
        timeout_seconds=get_inference_timeout_seconds(),
        operation_name="adversarial_review",
    )
    await rate_limiter.record_usage_and_audit(
        user=current_user,
        db=db,
        endpoint="/api/adversarial-review",
        model_used="cognitive_red_team",
        prompt_tokens=est_in,
        completion_tokens=estimate_tokens(critique_summary or ""),
    )
    return AdversarialReviewResponse(
        vulnerabilities=vulnerabilities,
        critique_summary=critique_summary,
        adversarial_score=adv_score,
        flagged_issues=flagged_issues
    )


@cognitive_router.post("/query/stream")
async def process_user_query_stream(
    request: QueryRequest,
    background_tasks: BackgroundTasks,
    http_request: Request,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
):
    """
    Streams the 5-phase cognitive synthesis in real-time via Server-Sent Events (SSE).
    Emits events: init, phase_start, token_chunk, matrix_update, consequence_forensics, complete.
    """
    from backend.vault_config_service import resolve_execution_preferences

    effective_model, effective_slot = await resolve_execution_preferences(
        user=current_user,
        requested_model=request.model,
        requested_key_slot=request.key_slot,
        db=db,
    )
    clean_image_b64, clean_image_mime = _validate_image_attachment(request.image_data, request.image_mime)
    est_in = estimate_tokens(request.query) + (512 if clean_image_b64 else 0) + 128
    ticket = await rate_limiter.check_and_reserve(
        request=http_request,
        user=current_user,
        estimated_input_tokens=est_in,
        scope="inference",
    )
    await set_pg_rls_context(db, str(current_user.id), current_user.role)

    conv_id = request.conversation_id
    conversation: Optional[Conversation] = None

    if conv_id:
        conversation = await db.get(Conversation, conv_id)
        if conversation and conversation.user_id != current_user.id and current_user.role != "ADMIN_OPERATOR":
            raise HTTPException(status_code=403, detail="Přístup ke konverzaci odepřen.")

    try:
        if not conversation:
            title_snippet = request.query[:45].strip()
            conv_id = str(conv_id) if conv_id else str(uuid.uuid4())
            conversation = Conversation(
                id=conv_id,
                user_id=str(current_user.id),
                title=f"Analýza: {title_snippet}...",
                ontology_domain=request.ontology_domain,
                created_at=datetime.now(timezone.utc),
                updated_at=datetime.now(timezone.utc),
            )
            db.add(conversation)
            await db.commit()
        else:
            conv_id = str(conversation.id)
            conversation.updated_at = datetime.now(timezone.utc)
            db.add(conversation)
            await db.commit()
    except Exception:
        await db.rollback()
        raise

    scoped_user_id = None if current_user.role == "ADMIN_OPERATOR" else str(current_user.id)

    async def event_generator():
        yield f"event: init\ndata: {json.dumps({'conversation_id': str(conv_id), 'status': 'connected'})}\n\n"
        await asyncio.sleep(0.01)

        await set_pg_rls_context(db, str(current_user.id), current_user.role)
        exp_mode = str(getattr(request, "experience_mode", None) or "STANDARD").strip().upper()
        # 1. Epistemic retrieval & Cache check
        context_memories: List[str] = []
        try:
            query_vec = await cognitive_service.generate_embedding(request.query)
            query_vec_64 = project_embedding_to_64d(query_vec)
            cached_record = None
            if not _is_sqlite_session(db):
                cache_stmt = select(VectorMemory)
                if scoped_user_id:
                    cache_stmt = cache_stmt.join(
                        Conversation, VectorMemory.conversation_id == Conversation.id
                    ).filter(Conversation.user_id == scoped_user_id)
                cache_stmt = (
                    cache_stmt
                    .filter(VectorMemory.memory_type == "semantic_cache")
                    .filter(VectorMemory.embedding_64.isnot(None))
                    .filter(VectorMemory.embedding_64.cosine_distance(query_vec_64) < 0.02)
                    .order_by(VectorMemory.embedding_64.cosine_distance(query_vec_64))
                    .limit(1)
                )
                cache_result = await db.execute(cache_stmt)
                cached_record = cache_result.scalar_one_or_none()

            if cached_record and cached_record.metadata_json:
                c_meta = cached_record.metadata_json
                cached_im = c_meta.get("impact_matrix", {}) or {}
                cached_score = float(cached_im.get("composite_score", 0.5) or 0.0)
                cached_mode = str(c_meta.get("experience_mode") or "STANDARD").strip().upper()
                if cached_mode == exp_mode and _is_cacheable_response(c_meta.get("answer"), cached_score):
                    yield f"event: cache_hit\ndata: {json.dumps({'status': 'cache_hit'})}\n\n"

                    answer_text = c_meta.get("answer", "")
                    words = answer_text.split()
                    chunk_size = 6
                    for i in range(0, len(words), chunk_size):
                        chunk = " ".join(words[i:i+chunk_size]) + " "
                        yield f"event: token_chunk\ndata: {json.dumps({'chunk': chunk, 'phase': 5})}\n\n"
                        await asyncio.sleep(0.01)

                    yield f"event: matrix_update\ndata: {json.dumps(cached_im)}\n\n"

                    complete_payload = {
                        "conversation_id": str(conv_id),
                        "message_id": str(uuid.uuid4()),
                        "answer": c_meta.get("answer", ""),
                        "cognitive_process": c_meta.get("cognitive_process", ""),
                        "follow_up_questions": c_meta.get("follow_up_questions", []),
                        "impact_matrix": cached_im,
                        "consequence_forensics": c_meta.get("consequence_forensics", None),
                        "cognitive_node_metrics": calculate_cognitive_node_metrics(c_meta.get("answer", "")).model_dump(),
                        "token_usage": {"prompt_tokens": 0, "completion_tokens": 0, "total_tokens": 0, "cost_usd": 0.0},
                        "related_memories_count": 1,
                        "created_at": datetime.now(timezone.utc).isoformat()
                    }
                    yield f"event: complete\ndata: {json.dumps(complete_payload)}\n\n"
                    return

            context_memories = await hybrid_retrieve_memories(
                db=db,
                query_text=request.query,
                query_vec=query_vec,
                top_k=3,
                user_id=scoped_user_id,
            )
        except Exception as exc:
            # PROČ: Zabraňuje InFailedSqlTransaction před následným zápisem zpráv ve streamu.
            if not _is_sqlite_session(db):
                try:
                    await db.rollback()
                    await set_pg_rls_context(db, str(current_user.id), current_user.role)
                except Exception as rb_exc:
                    logger.warning("Streaming pgvector rollback failed: %s", rb_exc)
            logger.debug(f"Streaming hybrid cache lookup note: {exc}")

        import time as _time
        timeout_s = min(45.0, float(get_inference_timeout_seconds()))
        deadline = _time.monotonic() + timeout_s

        # Execute cognitive query with timeout
        try:
            answer, thoughts, follow_ups, impact_matrix, consequence_forensics, token_stats, adv_score, flagged_issues = await run_with_timeout(
                cognitive_service.process_query(
                    query=request.query,
                    ontology_domain=request.ontology_domain,
                    context_memories=context_memories,
                    enable_thinking=request.enable_thinking,
                    history=request.history,
                    image_data=clean_image_b64,
                    image_mime=clean_image_mime,
                    preferred_model=effective_model,
                    preferred_slot=effective_slot,
                    experience_mode=exp_mode,
                    deadline_monotonic=deadline,
                ),
                timeout_seconds=timeout_s,
                operation_name="cognitive_query_stream",
            )
        except HTTPException as http_exc:
            detail_obj = http_exc.detail if isinstance(http_exc.detail, dict) else {}
            err_payload = {
                "error_code": str(detail_obj.get("error_code") or f"HTTP_{http_exc.status_code}"),
                "user_message": str(
                    detail_obj.get("user_message")
                    or (http_exc.detail if isinstance(http_exc.detail, str) else None)
                    or "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
                ),
                "retry_after_seconds": int(detail_obj.get("retry_after_seconds") or 0),
            }
            yield f"event: error\ndata: {json.dumps(err_payload, ensure_ascii=False)}\n\n"
            return
        except Exception as stream_exc:
            logger.warning("Streaming inference error degraded cleanly: %s", stream_exc)
            err_payload = {
                "error_code": "STREAM_INFERENCE_UNAVAILABLE",
                "user_message": "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu.",
                "retry_after_seconds": 0,
            }
            yield f"event: error\ndata: {json.dumps(err_payload, ensure_ascii=False)}\n\n"
            return
        await rate_limiter.record_usage_and_audit(
            user=current_user,
            db=db,
            endpoint="/api/query/stream",
            model_used=effective_model or "cognitive_service",
            prompt_tokens=est_in,
            completion_tokens=estimate_tokens(answer or ""),
        )

        # Stream answer chunks for typewriter effect
        words = answer.split()
        chunk_size = 5
        for i in range(0, len(words), chunk_size):
            chunk = " ".join(words[i:i+chunk_size]) + " "
            yield f"event: token_chunk\ndata: {json.dumps({'chunk': chunk, 'phase': 4})}\n\n"
            await asyncio.sleep(0.008)

        im_dump = impact_matrix.model_dump() if hasattr(impact_matrix, "model_dump") else (impact_matrix or {})
        yield f"event: matrix_update\ndata: {json.dumps(im_dump)}\n\n"

        cf_dump = consequence_forensics.model_dump() if hasattr(consequence_forensics, "model_dump") else (consequence_forensics or {})
        if cf_dump:
            yield f"event: consequence_forensics\ndata: {json.dumps(cf_dump)}\n\n"

        await set_pg_rls_context(db, str(current_user.id), current_user.role)
        now_dt = datetime.now(timezone.utc)
        now_ms = int(now_dt.timestamp() * 1000)
        domain_val = request.ontology_domain or "SYSTEMS_INTELLIGENCE"
        asst_msg_id = str(uuid.uuid4())
        user_msg = Message(
            id=str(uuid.uuid4()),
            conversation_id=str(conv_id),
            user_id=str(current_user.id),
            thread_id=str(conv_id),
            thread_title=conversation.title,
            role="user",
            content=request.query,
            domain=domain_val,
            timestamp_ms=now_ms,
            created_at=now_dt,
            updated_at=now_dt,
        )
        db.add(user_msg)

        asst_msg = Message(
            id=asst_msg_id,
            conversation_id=str(conv_id),
            user_id=str(current_user.id),
            thread_id=str(conv_id),
            thread_title=conversation.title,
            role="assistant",
            content=answer,
            cognitive_thoughts=thoughts,
            cognitive_process=thoughts or "",
            follow_up_questions=follow_ups,
            composite_score=float(getattr(impact_matrix, "composite_score", 0.0) or 0.0),
            domain=domain_val,
            timestamp_ms=now_ms,
            created_at=now_dt,
            updated_at=now_dt,
        )
        db.add(asst_msg)

        stream_scores = {
            "SYS": float(getattr(impact_matrix, "sys", 0.5) if getattr(impact_matrix, "sys", None) is not None else 0.5),
            "ECON": float(getattr(impact_matrix, "econ", 0.5) if getattr(impact_matrix, "econ", None) is not None else 0.5),
            "PSYCH": float(getattr(impact_matrix, "psych", 0.5) if getattr(impact_matrix, "psych", None) is not None else 0.5),
            "ECO": float(getattr(impact_matrix, "eco", 0.5) if getattr(impact_matrix, "eco", None) is not None else 0.5),
            "LAW": float(getattr(impact_matrix, "law", 0.5) if getattr(impact_matrix, "law", None) is not None else 0.5),
            "SEC": float(getattr(impact_matrix, "sec", 0.5) if getattr(impact_matrix, "sec", None) is not None else 0.5),
            "PHYS": float(getattr(impact_matrix, "phys", 0.5) if getattr(impact_matrix, "phys", None) is not None else 0.5),
            "SOC": float(getattr(impact_matrix, "soc", 0.5) if getattr(impact_matrix, "soc", None) is not None else 0.5),
        }
        stream_weights = {d: 0.125 for d in ("SYS", "ECON", "PSYCH", "ECO", "LAW", "SEC", "PHYS", "SOC")}
        try:
            stream_gk = GatekeeperG1G6.validate_and_sanitize(
                query=request.query,
                domain_scores=stream_scores,
                domain_weights=request.domain_weights,
                strict_tensor_gates=False,
            )
            stream_scores = stream_gk.sanitized_domain_scores
            stream_weights = stream_gk.sanitized_domain_weights
        except GatekeeperChainException as gk_exc:
            logger.warning("Streaming ImpactMatrixMetric Gatekeeper soft fallback: %s", gk_exc)

        stream_deep_dive = [
            d for d in ("SYS", "ECON", "PSYCH", "ECO", "LAW", "SEC", "PHYS", "SOC")
            if stream_weights[d] >= 0.13 or stream_scores[d] < 0.40
        ]
        metric_record = ImpactMatrixMetric(
            id=str(uuid.uuid4()),
            message_id=asst_msg_id,
            conversation_id=str(conv_id),
            sys=stream_scores["SYS"], econ=stream_scores["ECON"], psych=stream_scores["PSYCH"],
            eco=stream_scores["ECO"], law=stream_scores["LAW"], sec=stream_scores["SEC"],
            phys=stream_scores["PHYS"], soc=stream_scores["SOC"],
            composite_score=impact_matrix.composite_score,
            dimension_weights=stream_weights,
            deep_dive_axes=stream_deep_dive,
            reasoning=impact_matrix.reasoning,
        )
        db.add(metric_record)

        try:
            await db.commit()
        except Exception as exc:
            await db.rollback()
            logger.error(f"Chyba při zápisu streamované konverzace: {exc}")

        if _is_cacheable_response(answer, getattr(impact_matrix, "composite_score", 0.0)):
            background_content = f"Dotaz: {request.query}\nOdpověď: {answer[:300]}"
            cache_meta = {
                "answer": answer, "cognitive_process": thoughts, "follow_up_questions": follow_ups,
                "impact_matrix": im_dump,
                "consequence_forensics": cf_dump,
                "experience_mode": exp_mode,
            }
            background_tasks.add_task(background_record_vector_memory, conversation_id=conv_id, content=request.query, memory_type="semantic_cache", metadata_json=cache_meta)
            background_tasks.add_task(background_record_vector_memory, conversation_id=conv_id, content=background_content, memory_type="semantic", metadata_json={"domain": request.ontology_domain, "composite_score": impact_matrix.composite_score})

        cog_metrics = calculate_cognitive_node_metrics(answer).model_dump()
        token_stats_dump = token_stats.model_dump() if hasattr(token_stats, "model_dump") else token_stats

        final_response_obj = {
            "conversation_id": str(conv_id),
            "message_id": asst_msg_id,
            "answer": answer,
            "cognitive_process": thoughts,
            "follow_up_questions": follow_ups,
            "impact_matrix": im_dump,
            "consequence_forensics": cf_dump,
            "cognitive_node_metrics": cog_metrics,
            "token_usage": token_stats_dump,
            "related_memories_count": len(context_memories),
            "created_at": asst_msg.created_at.isoformat(),
            "adversarial_score": adv_score,
            "flagged_issues": flagged_issues
        }
        yield f"event: complete\ndata: {json.dumps(final_response_obj)}\n\n"

    return StreamingResponse(
        event_generator(),
        media_type="text/event-stream",
        headers={
            "Cache-Control": "no-cache",
            "Connection": "keep-alive",
            "X-Accel-Buffering": "no",
            "X-RateLimit-Limit": str(ticket.limit),
            "X-RateLimit-Remaining": str(ticket.remaining),
        }
    )

