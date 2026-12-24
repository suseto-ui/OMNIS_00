"""O.M.N.I.S. APEX v4.6.0-GA — Adaptive Semantic Router & Dual-Space Hybrid RAG."""

from .adaptive_semantic_router import (
    CANONICAL_ECO_MODEL,
    CANONICAL_PRO_MODEL,
    SEMANTIC_CACHE_MIN_SIMILARITY,
    CacheEntry,
    OmnisSemanticCache,
    RouterTier,
    RoutingDecision,
    build_dual_space_hybrid_rrf_sql,
    compute_rrf_fusion,
    compute_token_compression_ratio,
    cosine_similarity,
    route_query,
)

__all__ = [
    "CANONICAL_ECO_MODEL",
    "CANONICAL_PRO_MODEL",
    "SEMANTIC_CACHE_MIN_SIMILARITY",
    "CacheEntry",
    "OmnisSemanticCache",
    "RouterTier",
    "RoutingDecision",
    "build_dual_space_hybrid_rrf_sql",
    "compute_rrf_fusion",
    "compute_token_compression_ratio",
    "cosine_similarity",
    "route_query",
]
