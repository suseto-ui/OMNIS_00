"""
O.M.N.I.S. APEX v4.6.0-GA — 3-Tier Adaptive Semantic Router & Dual-Space Hybrid RAG Helper.

Stav integrace: IMPLEMENTED_UNWIRED (modul není zatím zapojen v živé cestě před
`assemble_omnis_cognitive_cycle`; používá jej skript `scripts/verify_hnsw_explain.py`
a jednotkové testy).

Úrovně směrování připravené pro vstup před `assemble_omnis_cognitive_cycle`:
  - TIER_0_CACHE: kosinová shoda v OmnisSemanticCache >= 0.96 při shodné verzi
    `prompt_policies`, `domain_context`, `embedding_model_id`, `embedding_dim`
    a přísné kontrole oprávnění uživatele (bez cross-tenant úniku).
  - TIER_1_FAST_ECO: režim BEGINNER/STANDARD nebo nízká komplexita (sigma < 0.20),
    směrováno na kanonický eco model (`gemini-3.5-flash-lite`) s až 70% kompresí rozpočtu.
  - TIER_2_FULL_AKGE: plný 5fázový ortogonální 8D cyklus s Dual-Gate G1–G6 a
    tokenovým rebalancováním (0.20 <= sigma < 0.60 -> 30 %, sigma >= 0.60 -> 0 %).
"""

from __future__ import annotations

import math
import threading
import time
from dataclasses import dataclass, field
from enum import Enum
from typing import Any, Dict, List, Optional, Sequence, Tuple

SEMANTIC_CACHE_MIN_SIMILARITY: float = 0.96
CANONICAL_ECO_MODEL: str = "gemini-3.5-flash-lite"
CANONICAL_PRO_MODEL: str = "gemini-3.8-flash"
CANONICAL_FALLBACK_GROQ: str = "llama-3.3-70b-versatile"
CANONICAL_FALLBACK_OPENROUTER: str = "openrouter/free"

DEFAULT_POLICY_VERSION: str = "omnis_8d_orthogonal_v46:v1"
DEFAULT_RRF_K: int = 60

_COMPLEXITY_KEYWORDS: Tuple[str, ...] = (
    "architektur",
    "migrac",
    "alembic",
    "postgresql",
    "pgvector",
    "sqlcipher",
    "gdpr",
    "eu ai act",
    "nis2",
    "zero-trust",
    "bezpečnost",
    "security",
    "red team",
    "circuit breaker",
    "spof",
    "audit",
    "smlouv",
    "§ 2161",
    "reklamac",
    "odpovědnost",
    "kaskád",
    "entropi",
    "perkolac",
)

_CONSUMER_LEGAL_KEYWORDS: Tuple[str, ...] = (
    "§ 2161",
    "občanský zákoník",
    "reklamac",
    "spotřebitel",
    "vada zboží",
    "odstoupení od smlouvy",
)

_VALID_AGE_DOMAINS = frozenset({"SYS", "ECON", "PSYCH", "ECO", "LAW", "SEC", "PHYS", "SOC"})


class RouterTier(str, Enum):
    TIER_0_CACHE = "TIER_0_CACHE"
    TIER_1_FAST_ECO = "TIER_1_FAST_ECO"
    TIER_2_FULL_AKGE = "TIER_2_FULL_AKGE"


@dataclass(frozen=True)
class CacheEntry:
    cache_key: str
    embedding: Tuple[float, ...]
    response_text: str
    policy_version: str
    owner_user_id: str
    domain_context: str = "GENERAL_ANALYSIS"
    embedding_model_id: str = "local-tfidf-64d"
    embedding_dim: int = 0
    allowed_roles: Tuple[str, ...] = ("STANDARD_USER", "AUDITOR", "ADMIN_OPERATOR")
    is_public_shared: bool = False
    model_used: str = CANONICAL_ECO_MODEL
    created_epoch: float = field(default_factory=time.time)
    metadata: Dict[str, Any] = field(default_factory=dict)

    def __post_init__(self) -> None:
        if self.embedding_dim <= 0 and self.embedding:
            object.__setattr__(self, "embedding_dim", len(self.embedding))


@dataclass(frozen=True)
class RoutingDecision:
    tier: RouterTier
    recommended_model: str
    compression_ratio: float
    budget_profile: str
    run_full_akge: bool
    cache_hit: bool
    similarity: float
    policy_version: str
    domain_context: str
    reason: str
    cached_response: Optional[str] = None
    cache_key: Optional[str] = None


def cosine_similarity(vec_a: Sequence[float], vec_b: Sequence[float]) -> float:
    """Kosinová podobnost odolná vůči NaN/Inf, nulovým vektorům a rozdílné délce."""
    if not vec_a or not vec_b or len(vec_a) != len(vec_b):
        return 0.0
    dot = 0.0
    norm_a = 0.0
    norm_b = 0.0
    for a_raw, b_raw in zip(vec_a, vec_b):
        if isinstance(a_raw, bool) or isinstance(b_raw, bool):
            return 0.0
        a = float(a_raw)
        b = float(b_raw)
        if not math.isfinite(a) or not math.isfinite(b):
            return 0.0
        dot += a * b
        norm_a += a * a
        norm_b += b * b
    if norm_a <= 1e-12 or norm_b <= 1e-12:
        return 0.0
    sim = dot / (math.sqrt(norm_a) * math.sqrt(norm_b))
    return max(-1.0, min(1.0, sim)) if math.isfinite(sim) else 0.0


def compute_token_compression_ratio(sigma: float) -> Tuple[float, str]:
    """
    Kanonické SSOT rebalancování tokenového rozpočtu:
      - sigma < 0.20          -> 0.70 (až 70 % komprese, MINIMAL)
      - 0.20 <= sigma < 0.60  -> 0.30 (30 % komprese, MODERATE)
      - sigma >= 0.60         -> 0.00 (0 % komprese, EXTENDED_FORENSIC)
    """
    if isinstance(sigma, bool) or not math.isfinite(float(sigma)):
        return 0.0, "EXTENDED_FORENSIC"
    safe_sigma = max(0.0, float(sigma))
    if safe_sigma < 0.20:
        return 0.70, "MINIMAL"
    if safe_sigma < 0.60:
        return 0.30, "MODERATE"
    return 0.0, "EXTENDED_FORENSIC"


def infer_domain_context(query: str) -> str:
    """Izoluje § 2161 odst. 5 OZ výhradně do DomainContext.CONSUMER_LEGAL."""
    lowered = (query or "").lower()
    if any(kw in lowered for kw in _CONSUMER_LEGAL_KEYWORDS):
        return "CONSUMER_LEGAL"
    return "GENERAL_ANALYSIS"


class OmnisSemanticCache:
    """
    Thread-safe sémantická cache s přísnou izolací oprávnění a verze prompt_policies.
    Hit nastane výhradně při:
      1. kosinové shodě >= min_similarity (výchozí 0.96),
      2. přesné shodě `policy_version`,
      3. autorizaci žadatele (vlastník nebo veřejný záznam pro povolenou roli).
    """

    def __init__(self, *, max_entries: int = 512, ttl_seconds: float = 3600.0) -> None:
        self._lock = threading.RLock()
        self._entries: Dict[str, CacheEntry] = {}
        self._max_entries = max(1, int(max_entries))
        self._ttl_seconds = max(1.0, float(ttl_seconds))

    def put(self, entry: CacheEntry) -> None:
        if not entry.embedding or not entry.policy_version or not entry.domain_context or not entry.embedding_model_id:
            return
        normalized_dim = entry.embedding_dim if entry.embedding_dim > 0 else len(entry.embedding)
        if normalized_dim != len(entry.embedding):
            raise ValueError(
                f"CacheEntry embedding_dim ({normalized_dim}) neodpovídá délce vektoru ({len(entry.embedding)})."
            )
        with self._lock:
            self._prune_expired_unlocked(time.time())
            if len(self._entries) >= self._max_entries and entry.cache_key not in self._entries:
                oldest_key = min(self._entries, key=lambda k: self._entries[k].created_epoch)
                self._entries.pop(oldest_key, None)
            self._entries[entry.cache_key] = entry

    def lookup(
        self,
        *,
        query_embedding: Optional[Sequence[float]],
        policy_version: str,
        user_id: str,
        user_role: str,
        domain_context: str = "GENERAL_ANALYSIS",
        embedding_model_id: str = "local-tfidf-64d",
        embedding_dim: Optional[int] = None,
        min_similarity: float = SEMANTIC_CACHE_MIN_SIMILARITY,
    ) -> Tuple[Optional[CacheEntry], float]:
        if not query_embedding or not policy_version or not user_id or not domain_context or not embedding_model_id:
            return None, 0.0

        now_epoch = time.time()
        role_upper = str(user_role or "STANDARD_USER").strip().upper()
        expected_domain = str(domain_context).strip().upper()
        expected_model = str(embedding_model_id).strip()
        expected_dim = int(embedding_dim) if embedding_dim is not None else len(query_embedding)
        if expected_dim != len(query_embedding):
            return None, 0.0

        best_entry: Optional[CacheEntry] = None
        best_sim = 0.0

        with self._lock:
            self._prune_expired_unlocked(now_epoch)
            for entry in self._entries.values():
                if entry.policy_version != policy_version:
                    continue
                if entry.domain_context.strip().upper() != expected_domain:
                    continue
                if entry.embedding_model_id.strip() != expected_model:
                    continue
                entry_dim = entry.embedding_dim if entry.embedding_dim > 0 else len(entry.embedding)
                if entry_dim != expected_dim:
                    continue
                is_owner = entry.owner_user_id == str(user_id)
                is_role_allowed = entry.is_public_shared and (
                    role_upper == "ADMIN_OPERATOR" or role_upper in {r.upper() for r in entry.allowed_roles}
                )
                if not (is_owner or is_role_allowed):
                    continue
                sim = cosine_similarity(query_embedding, entry.embedding)
                if sim > best_sim:
                    best_sim = sim
                    best_entry = entry

        if best_entry is not None and best_sim >= min_similarity:
            return best_entry, round(best_sim, 6)
        return None, round(best_sim, 6)

    def _prune_expired_unlocked(self, now_epoch: float) -> None:
        cutoff = now_epoch - self._ttl_seconds
        expired = [k for k, v in self._entries.items() if v.created_epoch < cutoff]
        for key in expired:
            self._entries.pop(key, None)


def _is_low_complexity_query(query: str) -> bool:
    cleaned = (query or "").strip()
    lowered = cleaned.lower()
    if len(cleaned) > 280 or len(cleaned.split()) > 45:
        return False
    return not any(kw in lowered for kw in _COMPLEXITY_KEYWORDS)


def route_query(
    *,
    query: str,
    user_id: str,
    user_role: str = "STANDARD_USER",
    experience_mode: str = "EXPERT",
    system_stress_sigma: float = 0.15,
    policy_version: str = DEFAULT_POLICY_VERSION,
    query_embedding: Optional[Sequence[float]] = None,
    embedding_model_id: str = "local-tfidf-64d",
    embedding_dim: Optional[int] = None,
    semantic_cache: Optional[OmnisSemanticCache] = None,
    min_domain_score: Optional[float] = None,
) -> RoutingDecision:
    """
    Deterministické 3úrovňové směrování dotazu připravené před `assemble_omnis_cognitive_cycle`
    (stav: IMPLEMENTED_UNWIRED).
    """
    exp_upper = str(experience_mode or "EXPERT").strip().upper()
    domain_ctx = infer_domain_context(query)
    compression_ratio, budget_profile = compute_token_compression_ratio(system_stress_sigma)

    # TIER 0: Sémantická cache (>= 0.96, shodná policy_version, domain_context, embedding_model_id, embedding_dim i RBAC)
    if semantic_cache is not None and query_embedding is not None:
        hit, sim = semantic_cache.lookup(
            query_embedding=query_embedding,
            policy_version=policy_version,
            user_id=user_id,
            user_role=user_role,
            domain_context=domain_ctx,
            embedding_model_id=embedding_model_id,
            embedding_dim=embedding_dim,
            min_similarity=SEMANTIC_CACHE_MIN_SIMILARITY,
        )
        if hit is not None:
            return RoutingDecision(
                tier=RouterTier.TIER_0_CACHE,
                recommended_model=hit.model_used,
                compression_ratio=1.0,
                budget_profile="CACHE_HIT",
                run_full_akge=False,
                cache_hit=True,
                similarity=sim,
                policy_version=policy_version,
                domain_context=domain_ctx,
                reason=f"Sémantická shoda {sim:.4f} >= {SEMANTIC_CACHE_MIN_SIMILARITY:.2f} (stejná policy verze i oprávnění).",
                cached_response=hit.response_text,
                cache_key=hit.cache_key,
            )
    else:
        sim = 0.0

    has_critical_axis = (
        min_domain_score is not None
        and math.isfinite(float(min_domain_score))
        and float(min_domain_score) < 0.40
    )
    low_complexity = _is_low_complexity_query(query)
    safe_sigma = max(0.0, float(system_stress_sigma)) if math.isfinite(float(system_stress_sigma)) else 1.0

    # TIER 1: Rychlá eco větev pro BEGINNER/STANDARD nebo jednoduché dotazy bez rizika
    if (
        (exp_upper in ("BEGINNER", "STANDARD") and not has_critical_axis and safe_sigma < 0.60)
        or (low_complexity and safe_sigma < 0.20 and not has_critical_axis and domain_ctx != "CONSUMER_LEGAL")
    ):
        return RoutingDecision(
            tier=RouterTier.TIER_1_FAST_ECO,
            recommended_model=CANONICAL_ECO_MODEL,
            compression_ratio=compression_ratio,
            budget_profile=budget_profile,
            run_full_akge=False,
            cache_hit=False,
            similarity=sim,
            policy_version=policy_version,
            domain_context=domain_ctx,
            reason=f"Nízká složitost nebo režim {exp_upper} (sigma={safe_sigma:.2f}); směrováno na {CANONICAL_ECO_MODEL}.",
        )

    # TIER 2: Plný 5fázový 8D AKGE cyklus s pro modelem při vyšším riziku/pnutí
    recommended_model = (
        CANONICAL_PRO_MODEL
        if (safe_sigma >= 0.60 or has_critical_axis or domain_ctx == "CONSUMER_LEGAL" or not low_complexity)
        else CANONICAL_ECO_MODEL
    )
    return RoutingDecision(
        tier=RouterTier.TIER_2_FULL_AKGE,
        recommended_model=recommended_model,
        compression_ratio=compression_ratio,
        budget_profile=budget_profile,
        run_full_akge=True,
        cache_hit=False,
        similarity=sim,
        policy_version=policy_version,
        domain_context=domain_ctx,
        reason=f"Plný 8D AKGE cyklus (sigma={safe_sigma:.2f}, budget={budget_profile}, model={recommended_model}).",
    )


def build_dual_space_hybrid_rrf_sql(
    *,
    use_v2_halfvec: bool = True,
    age_node_code: Optional[str] = None,
    rrf_k: int = DEFAULT_RRF_K,
) -> str:
    """
    Generuje parametrizovaný PostgreSQL 17 dotaz pro Dual-Space Hybridní RAG:
      - Dense v2 (`embedding_v2 halfvec(768)`) s fallbackem na offline-paritní 64D (`embedding_64`).
      - Sparse full-text (`content_tsv` + `public.omnis_unaccent_simple` GIN).
      - Reciprocal Rank Fusion: `1 / (rrf_k + rank_dense) + 1 / (rrf_k + rank_sparse)`.
      - Volitelné napojení na vrchol Apache AGE grafu `omnis_causal_graph` přes `age_node_code`.
    """
    safe_k = max(1, int(rrf_k))
    vector_col_expr = (
        "(vm.embedding_v2 <=> CAST(:query_vec_768 AS halfvec(768)))"
        if use_v2_halfvec
        else "(vm.embedding_64 <=> CAST(:query_vec_64 AS vector(64)))"
    )
    non_null_col = "vm.embedding_v2 IS NOT NULL" if use_v2_halfvec else "vm.embedding_64 IS NOT NULL"
    age_filter = ""
    if age_node_code:
        clean_code = age_node_code.strip().upper()
        if clean_code in _VALID_AGE_DOMAINS:
            age_filter = "AND vm.age_node_code = :age_node_code"

    return f"""
WITH dense AS (
    SELECT vm.id::text AS doc_id,
           vm.content,
           vm.age_node_code,
           {vector_col_expr} AS cosine_distance,
           ROW_NUMBER() OVER (ORDER BY {vector_col_expr} ASC) AS dense_rank
    FROM public.vector_memories vm
    WHERE {non_null_col}
      AND vm.memory_type <> 'semantic_cache'
      {age_filter}
    ORDER BY cosine_distance ASC
    LIMIT :search_limit
),
sparse AS (
    SELECT vm.id::text AS doc_id,
           vm.content,
           vm.age_node_code,
           ts_rank_cd(vm.content_tsv, plainto_tsquery('simple', public.omnis_unaccent_simple(:query_text))) AS lexical_score,
           ROW_NUMBER() OVER (
               ORDER BY ts_rank_cd(vm.content_tsv, plainto_tsquery('simple', public.omnis_unaccent_simple(:query_text))) DESC
           ) AS sparse_rank
    FROM public.vector_memories vm
    WHERE vm.content_tsv @@ plainto_tsquery('simple', public.omnis_unaccent_simple(:query_text))
      AND vm.memory_type <> 'semantic_cache'
      {age_filter}
    ORDER BY lexical_score DESC
    LIMIT :search_limit
),
fused AS (
    SELECT COALESCE(d.doc_id, s.doc_id) AS doc_id,
           COALESCE(d.content, s.content) AS content,
           COALESCE(d.age_node_code, s.age_node_code) AS age_node_code,
           d.cosine_distance,
           s.lexical_score,
           (
               COALESCE(1.0 / ({safe_k} + d.dense_rank), 0.0) +
               COALESCE(1.0 / ({safe_k} + s.sparse_rank), 0.0)
           ) AS rrf_score
    FROM dense d
    FULL OUTER JOIN sparse s ON d.doc_id = s.doc_id
)
SELECT doc_id, content, age_node_code, cosine_distance, lexical_score, rrf_score
FROM fused
ORDER BY rrf_score DESC, doc_id ASC
LIMIT :final_limit;
""".strip()


def compute_rrf_fusion(
    dense_ids: Sequence[str],
    sparse_ids: Sequence[str],
    *,
    rrf_k: int = DEFAULT_RRF_K,
    age_boost_ids: Optional[Dict[str, float]] = None,
    limit: int = 5,
) -> List[Tuple[str, float]]:
    """
    Deterministický Reciprocal Rank Fusion výpočet (1:1 s SQL CTE výše),
    volitelně obohacený o kauzální váhu sousedství z grafu Apache AGE `omnis_causal_graph`.
    """
    safe_k = max(1, int(rrf_k))
    scores: Dict[str, float] = {}
    for rank, doc_id in enumerate(dense_ids, start=1):
        scores[doc_id] = scores.get(doc_id, 0.0) + (1.0 / (safe_k + rank))
    for rank, doc_id in enumerate(sparse_ids, start=1):
        scores[doc_id] = scores.get(doc_id, 0.0) + (1.0 / (safe_k + rank))
    if age_boost_ids:
        for doc_id, boost in age_boost_ids.items():
            if doc_id in scores and math.isfinite(float(boost)) and float(boost) > 0.0:
                scores[doc_id] += float(boost)
    ranked = sorted(scores.items(), key=lambda kv: (-round(kv[1], 10), kv[0]))
    return [(doc_id, round(score, 6)) for doc_id, score in ranked[: max(1, int(limit))]]
