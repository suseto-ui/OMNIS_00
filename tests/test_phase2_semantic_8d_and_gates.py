"""
O.M.N.I.S. APEX v4.6.0-GA — FÁZE 2 regresní testy (kompatibilní s pytest i pure-stdlib unittest).

Ověřuje:
1. Veto efekt váženého harmonického průměru H_w při LAW = 0.08 i s minimální vahou w_min = 0.04.
2. Průchod bohatého 8D analytického textu přes Dual-Gate G1–G6 bez falešné výjimky.
3. Fail-closed blokaci systémového pnutí sigma >= 0.85 na bráně G5 (vč. NaN a záporných hodnot).
4. Normalizovanou 8D Shannonovu entropii (ln(8) = 2.07944) a klasifikaci NOMINAL / WARNING / BLOCKED.
5. Nahrazení zastaralého 4D vzorce v evaluate_impact_matrix_guarded 8D harmonickým průměrem + red_team_penalty.
6. Paritu výpočtových konstant a vektorů mezi Pythonem a Kotlin souborem AkgeTensorKernel.kt.
7. Přítomnost seed záznamu omnis_8d_orthogonal_v46 v DEFAULT_PROMPT_POLICIES (vault_config_service.py).
"""

from __future__ import annotations

import ast
import math
import pathlib
import re
import unittest

from backend.csr_graph import DOMAINS_8D, SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS
from backend.gateway.gatekeeper import (
    ENTROPY_WARNING_THRESHOLD_NATS,
    MAX_SYSTEM_STRESS_SIGMA,
    PERCOLATION_THRESHOLD_PC,
    W_MIN_DOMAIN_WEIGHT,
    GatekeeperChainException,
    GatekeeperG1G6,
    classify_entropy_status,
    evaluate_impact_matrix_guarded,
)

ROOT = pathlib.Path(__file__).resolve().parent.parent


def _python_normalize_weights(
    weights: dict[str, float] | None,
    w_min: float = W_MIN_DOMAIN_WEIGHT,
) -> dict[str, float]:
    n_axes = len(DOMAINS_8D)
    uniform = 1.0 / n_axes
    if not weights:
        return {d: uniform for d in DOMAINS_8D}
    ci = {str(k).strip().upper(): v for k, v in weights.items()}
    raw_w = {
        d: min(1e9, max(0.0, float(ci.get(d, uniform))))
        if not isinstance(ci.get(d, uniform), bool) and math.isfinite(float(ci.get(d, uniform)))
        else uniform
        for d in DOMAINS_8D
    }
    if sum(raw_w.values()) <= 0.0:
        return {d: uniform for d in DOMAINS_8D}
    fixed: dict[str, float] = {}
    remaining = set(DOMAINS_8D)
    while remaining:
        rem_budget = 1.0 - len(fixed) * w_min
        rem_sum = sum(raw_w[d] for d in remaining)
        if rem_sum <= 0.0:
            even = rem_budget / len(remaining)
            for d in remaining:
                fixed[d] = even
            break
        clamped = [d for d in remaining if (raw_w[d] / rem_sum) * rem_budget < w_min - 1e-12]
        if not clamped:
            for d in remaining:
                fixed[d] = (raw_w[d] / rem_sum) * rem_budget
            break
        for d in clamped:
            fixed[d] = w_min
            remaining.remove(d)
    rounded = {d: round(fixed[d], 6) for d in DOMAINS_8D}
    diff = round(1.0 - sum(rounded.values()), 6)
    if diff != 0.0:
        max_axis = max(DOMAINS_8D, key=lambda ax: rounded[ax])
        rounded[max_axis] = round(rounded[max_axis] + diff, 6)
    return rounded


def _python_hw(
    scores: dict[str, float],
    weights: dict[str, float] | None = None,
    p_red_team: float = 0.0,
) -> float:
    norm_w = _python_normalize_weights(weights)
    ci_s = {str(k).strip().upper(): v for k, v in scores.items()}
    inv_sum = 0.0
    for d in DOMAINS_8D:
        raw = ci_s.get(d, 0.5)
        if isinstance(raw, bool) or raw is None:
            s = 0.5
        else:
            val = float(raw)
            s = max(0.01, min(1.0, val)) if math.isfinite(val) else 0.5
        inv_sum += norm_w[d] / s
    return round(max(0.0, min(1.0, (1.0 / inv_sum) - p_red_team)), 4)


class TestPhase2Semantic8DAndGates(unittest.TestCase):
    def test_veto_effect_law_0_08_even_with_minimum_weight(self) -> None:
        scores = {d: 0.95 for d in DOMAINS_8D}
        scores["LAW"] = 0.08
        skewed_weights = {
            "SYS": 1.0,
            "ECON": 0.0,
            "PSYCH": 0.0,
            "ECO": 0.0,
            "LAW": 0.0,
            "SEC": 0.0,
            "PHYS": 0.0,
            "SOC": 0.0,
        }
        res = evaluate_impact_matrix_guarded(
            query="Audit smluvního invariantu LAW při extrémním převážení SYS osy",
            domain_scores=scores,
            domain_weights=skewed_weights,
            system_stress_sigma=0.12,
        )
        self.assertAlmostEqual(sum(res["sanitized_domain_weights"].values()), 1.0, places=6)
        self.assertAlmostEqual(res["sanitized_domain_weights"]["LAW"], W_MIN_DOMAIN_WEIGHT, places=6)
        self.assertAlmostEqual(res["sanitized_domain_weights"]["SYS"], 0.72, places=6)
        self.assertLess(res["composite_score"], 0.70)
        self.assertEqual(res["win_win_win_score"], res["composite_score"])
        self.assertIn("LAW", res["deep_dive_axes"])
        self.assertIn("SYS", res["deep_dive_axes"])
        self.assertIn("ECON", res["marginal_axes"])

    def test_rich_8d_analytical_output_passes_g1_g6(self) -> None:
        rich_query = (
            "SYS [Diagnóza / Riziko]: SPOF v uzlu -> [Mechanismus]: zámek -> [Opatření / Invariant]: outbox. "
            "ECON [Diagnóza / Riziko]: tokenový dluh -> [Mechanismus]: duplicita -> [Opatření / Invariant]: router. "
            "LAW [Diagnóza / Riziko]: GDPR čl. 32 -> [Mechanismus]: logování -> [Opatření / Invariant]: hash-chain. "
            "PHYS [Diagnóza / Riziko]: 429/503 -> [Mechanismus]: retry storm -> [Opatření / Invariant]: jitter."
        )
        scores = {
            "SYS": 0.89,
            "ECON": 0.86,
            "PSYCH": 0.84,
            "ECO": 0.88,
            "LAW": 0.91,
            "SEC": 0.92,
            "PHYS": 0.82,
            "SOC": 0.85,
        }
        res = evaluate_impact_matrix_guarded(
            query=rich_query,
            domain_scores=scores,
            domain_weights={"SYS": 0.40, "LAW": 0.30, "PHYS": 0.20, "ECON": 0.10},
            system_stress_sigma=0.14,
            red_team_penalty=0.02,
        )
        self.assertEqual(len(res["gate_audit_trail"]), 6)
        self.assertTrue(all(step["passed"] for step in res["gate_audit_trail"]))
        self.assertEqual(res["w_min"], 0.04)
        self.assertEqual(res["percolation_threshold_pc"], 0.38)
        self.assertEqual(
            res["composite_score"],
            round(max(0.0, min(1.0, res["harmonic_mean_8d"] - 0.02)), 4),
        )
        # Bez zastaralých umělých spodních podlah 40/45/50
        self.assertEqual(res["economic_viability"], 86.0)
        self.assertEqual(res["technical_elegance"], 89.0)
        self.assertEqual(res["eco_social_regeneration"], 88.0)
        self.assertEqual(res["psychological_acceptance"], 84.0)

    def test_gate5_blocks_sigma_ge_0_85_and_invalid(self) -> None:
        for bad_sigma in (0.85, 0.92, 1.0, -0.05, float("nan"), float("inf")):
            with self.assertRaises(GatekeeperChainException) as ctx:
                GatekeeperG1G6.validate_and_sanitize(
                    query="Validní kontrola prahu systémového pnutí sigma",
                    domain_scores={d: 0.8 for d in DOMAINS_8D},
                    system_stress_sigma=bad_sigma,
                    strict_tensor_gates=True,
                )
            self.assertEqual(ctx.exception.gate_id, "G5")

    def test_8d_shannon_entropy_thresholds_and_low_axis_unclamped_floor(self) -> None:
        self.assertEqual(classify_entropy_status(1.50), "NOMINAL")
        self.assertEqual(classify_entropy_status(1.90), "WARNING")
        self.assertEqual(classify_entropy_status(math.log(8)), "WARNING")
        self.assertEqual(classify_entropy_status(2.08), "BLOCKED")
        self.assertEqual(classify_entropy_status(float("nan")), "BLOCKED")

        # Uniform 8D -> entropy = ln(8) ≈ 2.07944 -> WARNING (< 2.08, nezablokováno)
        uniform = {d: 0.8 for d in DOMAINS_8D}
        res_u = evaluate_impact_matrix_guarded(
            query="Test uniformní 8D entropie nad osmi osami",
            domain_scores=uniform,
        )
        self.assertAlmostEqual(res_u["shannon_entropy"], math.log(8), places=4)
        self.assertEqual(res_u["entropy_status"], "WARNING")
        self.assertLess(res_u["shannon_entropy"], SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS)

        # Skewed 8D -> nízká entropie < 1.90 -> NOMINAL
        skewed = {"SYS": 1.0, "ECON": 0.1, "PSYCH": 0.05, "ECO": 0.05, "LAW": 1.0, "SEC": 0.05, "PHYS": 0.05, "SOC": 0.05}
        res_s = evaluate_impact_matrix_guarded(
            query="Test koncentrovaného 8D vektoru s nízkou entropií",
            domain_scores=skewed,
        )
        self.assertLess(res_s["shannon_entropy"], ENTROPY_WARNING_THRESHOLD_NATS)
        self.assertEqual(res_s["entropy_status"], "NOMINAL")
        # Ověření odstranění starých 4D podlah 40/45/50
        self.assertEqual(res_s["economic_viability"], 10.0)
        self.assertEqual(res_s["eco_social_regeneration"], 5.0)
        self.assertEqual(res_s["psychological_acceptance"], 5.0)

    def test_cross_language_parity_with_akge_tensor_kernel_kt(self) -> None:
        kt_path = ROOT / "app/src/main/java/com/example/engine/AkgeTensorKernel.kt"
        kt_src = kt_path.read_text(encoding="utf-8")

        def _extract_kt_num(const_name: str) -> float:
            m = re.search(rf"const val {const_name}\s*:\s*\w+\s*=\s*([0-9.]+)f?", kt_src)
            self.assertIsNotNone(m, f"Missing {const_name} in AkgeTensorKernel.kt")
            return float(m.group(1))

        self.assertEqual(_extract_kt_num("W_MIN_DOMAIN_WEIGHT"), W_MIN_DOMAIN_WEIGHT)
        self.assertEqual(_extract_kt_num("PERCOLATION_THRESHOLD_PC"), PERCOLATION_THRESHOLD_PC)
        self.assertEqual(_extract_kt_num("MAX_SYSTEM_STRESS_SIGMA"), MAX_SYSTEM_STRESS_SIGMA)
        self.assertEqual(_extract_kt_num("ENTROPY_WARNING_THRESHOLD_NATS"), ENTROPY_WARNING_THRESHOLD_NATS)
        self.assertEqual(_extract_kt_num("SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS"), SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS)
        self.assertIn("fun normalizeDomainWeights(", kt_src)
        self.assertIn("fun computeNormalized8dEntropy(", kt_src)
        self.assertIn("fun classifyEntropyStatus(", kt_src)

        # Vektory shodné s AkgeCsrAndResilienceTest.kt
        uniform = {d: 1.0 for d in DOMAINS_8D}
        self.assertEqual(_python_hw(uniform, p_red_team=0.0), 1.0)
        bottleneck = {**uniform, "LAW": 0.08}
        self.assertEqual(_python_hw(bottleneck, p_red_team=0.0), 0.4103)
        self.assertEqual(_python_hw(bottleneck, p_red_team=0.60), 0.0)
        corrupt = {
            "SYS": 0.0,
            "ECON": float("nan"),
            "PSYCH": float("inf"),
            "ECO": 1.0,
            "LAW": 1.0,
            "SEC": 1.0,
            "PHYS": 1.0,
            "SOC": 1.0,
        }
        self.assertAlmostEqual(_python_hw(corrupt, p_red_team=0.0), 0.0734, places=4)

        # 1:1 shoda mezi evaluate_impact_matrix_guarded a referenčním výpočtem
        custom_weights = {"SYS": 0.45, "LAW": 0.30, "PHYS": 0.15}
        custom_scores = {
            "SYS": 0.90,
            "ECON": 0.80,
            "PSYCH": 0.75,
            "ECO": 0.82,
            "LAW": 0.08,
            "SEC": 0.91,
            "PHYS": 0.84,
            "SOC": 0.79,
        }
        guarded = evaluate_impact_matrix_guarded(
            query="Paritní výpočet Python vs Kotlin vážené 8D matice",
            domain_scores=custom_scores,
            domain_weights=custom_weights,
            red_team_penalty=0.02,
        )
        self.assertEqual(
            guarded["composite_score"],
            _python_hw(custom_scores, custom_weights, p_red_team=0.02),
        )

    def test_prompt_policy_seed_omnis_8d_orthogonal_v46_exists(self) -> None:
        vault_path = ROOT / "backend/vault_config_service.py"
        tree = ast.parse(vault_path.read_text(encoding="utf-8"), filename=str(vault_path))
        policies = None
        for node in tree.body:
            if isinstance(node, ast.AnnAssign) and isinstance(node.target, ast.Name):
                if node.target.id == "DEFAULT_PROMPT_POLICIES":
                    policies = ast.literal_eval(node.value)
                    break
        self.assertIsNotNone(policies, "DEFAULT_PROMPT_POLICIES not found in vault_config_service.py")
        keys = {p["policy_key"]: p for p in policies}
        self.assertIn("omnis_8d_orthogonal_v46", keys)
        seed = keys["omnis_8d_orthogonal_v46"]
        self.assertEqual(seed["config_json"]["version"], "4.6.0-GA")
        self.assertEqual(seed["config_json"]["w_min"], 0.04)
        self.assertEqual(seed["config_json"]["sigma_max_exclusive"], 0.85)
        self.assertEqual(seed["config_json"]["entropy_warning_nats"], 1.90)
        self.assertEqual(seed["config_json"]["entropy_blocked_nats"], 2.08)
        self.assertEqual(seed["config_json"]["percolation_threshold_pc"], 0.38)
        self.assertEqual(seed["config_json"]["consumer_legal_isolation"], "DomainContext.CONSUMER_LEGAL")
        self.assertIn("[Diagnóza / Riziko] -> [Mechanismus] -> [Opatření / Invariant]", seed["content_text"])


if __name__ == "__main__":
    unittest.main()
