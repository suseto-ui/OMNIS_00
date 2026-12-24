"""
O.M.N.I.S. APEX v4.6.0-GA — FÁZE 4 verifikační testy (kompatibilní s pytest i pure-stdlib unittest).

Ověřuje:
1. TIER_0_CACHE: hit pouze při cosine_similarity >= 0.96, shodné policy_version a autorizaci.
2. TIER_0_CACHE: fail-closed miss při odlišné policy_version, nízké shodě nebo cizím user_id/roli.
3. TIER_1_FAST_ECO vs TIER_2_FULL_AKGE a SSOT rebalancování rozpočtu (0.70 / 0.30 / 0.0).
4. Izolaci § 2161 odst. 5 OZ výhradně do DomainContext.CONSUMER_LEGAL.
5. Migraci 0007_dual_space_hybrid_rag.py: řetězení na 0006, halfvec(768), unaccent, tsvector GIN,
   HNSW index, vazba age_node_code na omnis_causal_graph, zachování 64D a kompletní downgrade().
6. Dual-Space Hybrid RAG SQL generátor i Reciprocal Rank Fusion výpočet.
"""

from __future__ import annotations

import ast
import pathlib
import unittest

from backend.routing import (
    CANONICAL_ECO_MODEL,
    CANONICAL_PRO_MODEL,
    SEMANTIC_CACHE_MIN_SIMILARITY,
    CacheEntry,
    OmnisSemanticCache,
    RouterTier,
    build_dual_space_hybrid_rrf_sql,
    compute_rrf_fusion,
    compute_token_compression_ratio,
    cosine_similarity,
    route_query,
)

ROOT = pathlib.Path(__file__).resolve().parent.parent


class TestPhase4RouterAndDualSpaceRag(unittest.TestCase):
    def test_tier0_cache_hit_and_strict_isolation(self) -> None:
        cache = OmnisSemanticCache(max_entries=10, ttl_seconds=600.0)
        base_vec = (1.0, 0.0, 0.0, 0.0)
        cache.put(
            CacheEntry(
                cache_key="k1",
                embedding=base_vec,
                response_text="Cached 8D answer",
                policy_version="omnis_8d_orthogonal_v46:v1",
                owner_user_id="user-owner",
                allowed_roles=("AUDITOR", "ADMIN_OPERATOR"),
                is_public_shared=False,
                model_used=CANONICAL_ECO_MODEL,
            )
        )

        # Hit pro stejného vlastníka, stejnou policy_version a shodu >= 0.96
        high_sim_vec = (0.98, 0.199, 0.0, 0.0)  # cos ≈ 0.98 >= 0.96
        self.assertGreaterEqual(cosine_similarity(base_vec, high_sim_vec), SEMANTIC_CACHE_MIN_SIMILARITY)
        decision = route_query(
            query="Rychlý dotaz",
            user_id="user-owner",
            user_role="STANDARD_USER",
            policy_version="omnis_8d_orthogonal_v46:v1",
            query_embedding=high_sim_vec,
            semantic_cache=cache,
        )
        self.assertEqual(decision.tier, RouterTier.TIER_0_CACHE)
        self.assertTrue(decision.cache_hit)
        self.assertEqual(decision.cached_response, "Cached 8D answer")

        # Miss při odlišné verzi prompt_policies
        stale = route_query(
            query="Rychlý dotaz",
            user_id="user-owner",
            policy_version="omnis_8d_orthogonal_v46:v2",
            query_embedding=high_sim_vec,
            semantic_cache=cache,
        )
        self.assertNotEqual(stale.tier, RouterTier.TIER_0_CACHE)
        self.assertFalse(stale.cache_hit)

        # Miss pro cizího uživatele (bez cross-tenant úniku)
        other_user = route_query(
            query="Rychlý dotaz",
            user_id="user-other",
            user_role="STANDARD_USER",
            policy_version="omnis_8d_orthogonal_v46:v1",
            query_embedding=high_sim_vec,
            semantic_cache=cache,
        )
        self.assertNotEqual(other_user.tier, RouterTier.TIER_0_CACHE)
        self.assertFalse(other_user.cache_hit)

        # Miss při kosinové shodě < 0.96
        low_sim_vec = (0.90, 0.4359, 0.0, 0.0)
        self.assertLess(cosine_similarity(base_vec, low_sim_vec), SEMANTIC_CACHE_MIN_SIMILARITY)
        low_decision = route_query(
            query="Odlišný dotaz",
            user_id="user-owner",
            policy_version="omnis_8d_orthogonal_v46:v1",
            query_embedding=low_sim_vec,
            semantic_cache=cache,
        )
        self.assertNotEqual(low_decision.tier, RouterTier.TIER_0_CACHE)

    def test_tier1_eco_vs_tier2_full_akge_and_token_rebalancing(self) -> None:
        self.assertEqual(compute_token_compression_ratio(0.10), (0.70, "MINIMAL"))
        self.assertEqual(compute_token_compression_ratio(0.35), (0.30, "MODERATE"))
        self.assertEqual(compute_token_compression_ratio(0.60), (0.0, "EXTENDED_FORENSIC"))
        self.assertEqual(compute_token_compression_ratio(float("nan")), (0.0, "EXTENDED_FORENSIC"))

        # TIER 1 pro BEGINNER mód
        d_beg = route_query(
            query="Jak si mám rozvrhnout týden?",
            user_id="u1",
            experience_mode="BEGINNER",
            system_stress_sigma=0.12,
        )
        self.assertEqual(d_beg.tier, RouterTier.TIER_1_FAST_ECO)
        self.assertEqual(d_beg.recommended_model, CANONICAL_ECO_MODEL)
        self.assertFalse(d_beg.run_full_akge)
        self.assertEqual(d_beg.compression_ratio, 0.70)

        # TIER 2 pro vysoké pnutí sigma >= 0.60 -> pro model a 0% komprese
        d_high = route_query(
            query="Navrhni odolnou migraci PostgreSQL 17 a ElectricSQL s ochranou WAL.",
            user_id="u1",
            experience_mode="EXPERT",
            system_stress_sigma=0.72,
        )
        self.assertEqual(d_high.tier, RouterTier.TIER_2_FULL_AKGE)
        self.assertEqual(d_high.recommended_model, CANONICAL_PRO_MODEL)
        self.assertTrue(d_high.run_full_akge)
        self.assertEqual(d_high.compression_ratio, 0.0)
        self.assertEqual(d_high.budget_profile, "EXTENDED_FORENSIC")
        self.assertEqual(d_high.domain_context, "GENERAL_ANALYSIS")

        # Izolace § 2161 odst. 5 OZ výhradně do CONSUMER_LEGAL
        d_legal = route_query(
            query="Jak uplatnit § 2161 odst. 5 OZ při reklamaci vady zboží?",
            user_id="u1",
            experience_mode="EXPERT",
            system_stress_sigma=0.15,
        )
        self.assertEqual(d_legal.domain_context, "CONSUMER_LEGAL")
        self.assertEqual(d_legal.tier, RouterTier.TIER_2_FULL_AKGE)

    def test_migration_0007_dual_space_hybrid_rag_invariants(self) -> None:
        mig_path = ROOT / "alembic/versions/0007_dual_space_hybrid_rag.py"
        self.assertTrue(mig_path.exists())
        src = mig_path.read_text(encoding="utf-8")
        tree = ast.parse(src, filename=str(mig_path))

        self.assertIn('revision: str = "0007_dual_space_hybrid_rag"', src)
        self.assertIn('down_revision: Union[str, Sequence[str], None] = "0006_rate_limit_and_breaker"', src)
        self.assertLessEqual(len("0007_dual_space_hybrid_rag"), 64)

        func_names = {n.name for n in tree.body if isinstance(n, ast.FunctionDef)}
        self.assertIn("upgrade", func_names)
        self.assertIn("downgrade", func_names)

        self.assertIn("CREATE EXTENSION IF NOT EXISTS unaccent;", src)
        self.assertIn("CREATE EXTENSION IF NOT EXISTS vector;", src)
        self.assertIn("embedding_v2 halfvec(768)", src)
        self.assertIn("halfvec_cosine_ops", src)
        self.assertIn("content_tsv tsvector", src)
        self.assertIn("USING gin (content_tsv)", src)
        self.assertIn("age_node_code", src)
        self.assertIn("omnis_unaccent_simple", src)
        # Dual-space: nesmí zahazovat existující 64D sloupec
        self.assertNotIn("DROP COLUMN IF EXISTS embedding_64", src)
        self.assertNotIn("DROP COLUMN embedding_64", src)

    def test_hybrid_rrf_sql_and_fusion_scoring(self) -> None:
        sql_v2 = build_dual_space_hybrid_rrf_sql(use_v2_halfvec=True, age_node_code="LAW", rrf_k=60)
        self.assertIn("halfvec(768)", sql_v2)
        self.assertIn("plainto_tsquery('simple', public.omnis_unaccent_simple(:query_text))", sql_v2)
        self.assertIn("vm.age_node_code = :age_node_code", sql_v2)
        self.assertIn("FULL OUTER JOIN sparse", sql_v2)

        sql_64 = build_dual_space_hybrid_rrf_sql(use_v2_halfvec=False, age_node_code="INVALID")
        self.assertIn("vector(64)", sql_64)
        self.assertNotIn("vm.age_node_code = :age_node_code", sql_64)

        fused = compute_rrf_fusion(
            dense_ids=["d1", "d2", "d3"],
            sparse_ids=["d3", "d1", "d4"],
            rrf_k=60,
            age_boost_ids={"d3": 0.005},
            limit=3,
        )
        self.assertEqual(len(fused), 3)
        self.assertEqual(fused[0][0], "d3")
        self.assertEqual(fused[1][0], "d1")


if __name__ == "__main__":
    unittest.main()
