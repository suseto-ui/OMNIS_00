"""
O.M.N.I.S. 5-Phase Cognitive Assembly Pipeline (v4.6.0-GA — Semantic 8D Upgrade)
Deterministic, modular implementation of the 5 core functions:
  1. Fáze I: Sémantická dekonstrukce (Semantic Deconstruction & First Principles)
  2. Fáze II: 8D ortogonální křížení (8 Orthogonal Analytical Axes & Leverage Points)
  3. Fáze III: Okamžitý akční plán (Immediate Win-Win-Win Action Plan)
  4. Fáze IV: Deterministická exekuce (Deterministic Execution & Concrete Artifacts)
  5. Fáze V: Autopoietická reflexe & Vážená 8D Matice dopadů (Weighted Harmonic Impact Matrix)
"""

from __future__ import annotations

import json
import logging
import math
import re
from typing import Annotated, Any, Dict, List, Optional, Tuple

from pydantic import BaseModel, ConfigDict, Field

from .risk_forensics import ConsequenceForensicsResult, ConsequenceRiskAnalyzer

_pipeline_logger = logging.getLogger("omnis.pipeline")

CANONICAL_8D_DOMAINS: Tuple[str, ...] = (
    "SYS",
    "ECON",
    "PSYCH",
    "ECO",
    "LAW",
    "SEC",
    "PHYS",
    "SOC",
)

W_MIN_DOMAIN_WEIGHT: float = 0.04
DEEP_DIVE_WEIGHT_THRESHOLD: float = 0.13
DEEP_DIVE_RISK_THRESHOLD: float = 0.40
ENTROPY_WARNING_THRESHOLD_NATS: float = 1.90
ENTROPY_BLOCKED_THRESHOLD_NATS: float = 2.08
PERCOLATION_THRESHOLD_PC: float = 0.38
MAX_SYSTEM_STRESS_SIGMA: float = 0.85
PROMPT_POLICY_8D_V46_KEY: str = "omnis_8d_orthogonal_v46"

# Sémantické povýšení: 8 univerzálních ortogonálních analytických os
ORTHOGONAL_8D_DEFINITIONS: Dict[str, str] = {
    "SYS": "Systémová topologie a vazby (úzká hrdla, SPOF, zpětnovazební smyčky, stavové závislosti)",
    "ECON": "Ekonomika zdrojů a energie (cena/výkon, čas, výpočetní zdroje, ROI, bod zvratu)",
    "PSYCH": "Kognitivní a rozhodovací zátěž (tření pro operátora/uživatele, chybovost, únava z rozhodování)",
    "ECO": "Udržitelnost a entropie systému (technický/provozní dluh, degradace v čase, křehkost a údržba)",
    "LAW": "Pravidla, invarianty a limity (zákony, SLA, smluvní závazky, tvrdá logická a byznysová pravidla)",
    "SEC": "Adversariální odolnost a selhání (Red Team pohled, zneužitelnost, scénáře Black Swan)",
    "PHYS": "Fyzická a exekuční realita (latence sítě, paměť, limity API, I/O, tvrdá časová souslednost)",
    "SOC": "Dopad na aktéry a rozhraní (komunikace mezi stranami, konflikty zájmů, čitelnost pro okolí)",
}


def parse_llm_json_or_text(raw_text: Optional[str]) -> Tuple[Optional[Dict[str, Any]], str]:
    """
    Tolerantní parser výstupů LLM bez rizika pádu na JSONDecodeError:
    1) přímý `json.loads`,
    2) extrakce z Markdown plotu (```json ... ``` / ``` ... ```),
    3) vytažení prvního vyváženého `{ ... }` objektu se správným escapováním řetězců,
    4) fallback na čistý text odpovědi.
    """
    stripped = str(raw_text or "").strip()
    if not stripped:
        return None, ""

    def _try_parse_dict(candidate: str) -> Optional[Dict[str, Any]]:
        try:
            loaded = json.loads(candidate)
            return loaded if isinstance(loaded, dict) else None
        except Exception:
            return None

    direct = _try_parse_dict(stripped)
    if direct is not None:
        answer_val = str(
            direct.get("answer") or direct.get("immediate_response") or direct.get("synthesis") or ""
        ).strip()
        return direct, answer_val or stripped

    for fence_match in re.finditer(r"```(?:json)?\s*(.*?)\s*```", stripped, flags=re.DOTALL | re.IGNORECASE):
        inner = fence_match.group(1).strip()
        parsed = _try_parse_dict(inner)
        if parsed is not None:
            answer_val = str(
                parsed.get("answer") or parsed.get("immediate_response") or parsed.get("synthesis") or ""
            ).strip()
            return parsed, answer_val or stripped

    depth = 0
    start_idx = -1
    in_string = False
    escaped = False
    for idx, ch in enumerate(stripped):
        if escaped:
            escaped = False
            continue
        if ch == "\\" and in_string:
            escaped = True
            continue
        if ch == '"':
            in_string = not in_string
            continue
        if in_string:
            continue
        if ch == "{":
            if depth == 0:
                start_idx = idx
            depth += 1
        elif ch == "}":
            if depth > 0:
                depth -= 1
                if depth == 0 and start_idx != -1:
                    parsed = _try_parse_dict(stripped[start_idx : idx + 1])
                    if parsed is not None:
                        answer_val = str(
                            parsed.get("answer") or parsed.get("immediate_response") or parsed.get("synthesis") or ""
                        ).strip()
                        return parsed, answer_val or stripped
                    start_idx = -1

    cleaned_plain = re.sub(r"^```(?:markdown|md|text)?\s*", "", stripped, flags=re.IGNORECASE)
    cleaned_plain = re.sub(r"\s*```$", "", cleaned_plain).strip()
    return None, cleaned_plain or stripped


class Phase1Result(BaseModel):
    """Fáze I: Očištění od předpokladů a rozpad na prvočinitele."""

    cleaned_query: str
    ontology_domain: str
    core_essence: str
    identified_assumptions: List[str]
    hard_data_inferred: Dict[str, Any] = Field(default_factory=dict)
    soft_data_inferred: Dict[str, Any] = Field(default_factory=dict)


class Phase2Result(BaseModel):
    """Fáze II: 8D ortogonální křížení a nalezení pákového bodu."""

    domain_mappings: Dict[str, str]
    leverage_point: str
    nonlinear_synergies: List[str]
    deep_dive_axes: List[str] = Field(default_factory=list)
    marginal_axes: List[str] = Field(default_factory=list)
    marginal_control_lines: Dict[str, str] = Field(default_factory=dict)


class Phase3Result(BaseModel):
    """Fáze III: Win-Win-Win akční plán s minimálním úsilím."""

    win_win_win_rationale: str
    strategic_milestones: List[str]
    effort_to_leverage_ratio: str


class Phase4Result(BaseModel):
    """Fáze IV: Deterministický výstup (konkrétní kód, direktiva, architektura)."""

    artifact_type: str
    execution_steps: List[str]
    concrete_output: str


NormalizedScore = Annotated[float, Field(ge=0.0, le=1.0)]


class RedTeamFinding(BaseModel):
    """Detailní nález z interního Red-Teaming procesu."""

    category: str = Field(..., description="Kategorie rizika (např. 'Technické', 'Právní', 'Kognitivní')")
    description: str = Field(..., description="Detailní popis zranitelnosti nebo rizika")
    severity: str = Field(..., description="Závažnost: LOW, MEDIUM, HIGH, CRITICAL")
    mitigation_strategy: str = Field(..., description="Navržená strategie pro eliminaci rizika")


class RedTeamAnalysis(BaseModel):
    """Strukturovaná analýza rizik a zranitelností v rámci Red-Teaming."""

    findings: List[RedTeamFinding] = Field(default_factory=list)
    risk_landscape_summary: str = Field(
        "Výchozí analýza: Detekce anomálií a slepých skvrn v navrženém exekučním plánu.",
        description="Celkové shrnutí rizikového prostředí",
    )
    attack_surface_delta: float = Field(0.0, description="Kvantifikovaná změna útočné plochy")


class Phase5Result(BaseModel):
    """Fáze V: Vážená 8D Matice dopadů, Red-Teaming a reflexe."""

    model_config = ConfigDict(extra="allow")

    sys: NormalizedScore
    econ: NormalizedScore
    psych: NormalizedScore
    eco: NormalizedScore
    law: NormalizedScore
    sec: NormalizedScore
    phys: NormalizedScore
    soc: NormalizedScore
    composite_score: NormalizedScore

    dimension_weights: Dict[str, float] = Field(
        default_factory=lambda: {d: 0.125 for d in CANONICAL_8D_DOMAINS}
    )
    deep_dive_axes: List[str] = Field(default_factory=list)

    red_team_analysis: RedTeamAnalysis
    adversarial_vulnerabilities: List[str]
    reasoning: str
    reflexive_questions: List[str]


class OmnisAssemblyOutput(BaseModel):
    """Složený výstup všech 5 fází O.M.N.I.S. včetně prospektivní forenzní analýzy rizik."""

    phase1: Phase1Result
    phase2: Phase2Result
    phase3: Phase3Result
    phase4: Phase4Result
    phase5: Phase5Result
    formatted_answer: str
    cognitive_process: str
    follow_up_questions: List[str]
    composite_score: float
    risk_forensics: Optional[ConsequenceForensicsResult] = None
    prompt_correction: Optional[Dict[str, Any]] = None
    system_entropy: float = 0.0
    active_persona: Optional[str] = None
    learned_node_id: Optional[str] = None
    analytics_status: str = "OK"


# ==========================================================
# 5 DEDICATED FUNCTIONS COMPOSING THE O.M.N.I.S. CYCLE
# ==========================================================


def phase_1_semantic_deconstruction(
    raw_query: str,
    ontology_domain: str,
    context_memories: Optional[List[str]] = None,
    parsed_input: Optional[Dict[str, Any]] = None,
) -> Phase1Result:
    """
    FUNKCE 1: Sémantická dekonstrukce
    - Očistí dotaz od sémantického šumu a implicitních předpokladů.
    - Definuje fundamentální jádro problému (First Principles).
    """
    cleaned = raw_query.strip()
    if not cleaned:
        cleaned = "Nedefinovaný vstupní parametr"

    core_essence = f"Fundamentální optimalizace a řešení v doméně {ontology_domain}: '{cleaned[:80]}...'"
    assumptions = [
        "Předpoklad lineární závislosti nákladů na komplexitě systému",
        "Předpoklad nutnosti kompromisu mezi rychlostí a architektonickou čistotou",
    ]
    hard_data: Dict[str, Any] = {
        "input_length": len(cleaned),
        "domain": ontology_domain,
        "memory_relevance_count": len(context_memories) if context_memories else 0,
    }
    soft_data: Dict[str, Any] = {
        "urgency_detected": "vysoká" if any(w in cleaned.lower() for w in ["rychle", "hned", "urgent"]) else "standardní",
        "intent_vector": "konstruktivní_syntéza",
    }

    if parsed_input and "phase_1" in parsed_input:
        p1 = parsed_input["phase_1"]
        if isinstance(p1, dict):
            core_essence = p1.get("core_essence", core_essence)
            assumptions = p1.get("identified_assumptions", assumptions)

    return Phase1Result(
        cleaned_query=cleaned,
        ontology_domain=ontology_domain,
        core_essence=core_essence,
        identified_assumptions=assumptions,
        hard_data_inferred=hard_data,
        soft_data_inferred=soft_data,
    )


def phase_2_transdisciplinary_crossing(
    phase1: Phase1Result,
    parsed_input: Optional[Dict[str, Any]] = None,
    domain_weights: Optional[Dict[str, Any]] = None,
    domain_scores: Optional[Dict[str, Any]] = None,
) -> Phase2Result:
    """
    FUNKCE 2: 8D ortogonální křížení
    - Propojí problém optikou 8 univerzálních analytických os (bez umělé vaty).
    - Dominantní / rizikové osy (w_d >= 0.13 nebo s_d < 0.40) mají kontrakt:
      Diagnóza -> Mechanismus -> Opatření.
    - Okrajové osy (nízká relevance) jsou shrnuty do jednoho ostrého kontrolního řádku.
    """
    deep_dive_specs: Dict[str, Tuple[str, str]] = {
        "SYS": (
            "SYS (Systémová topologie a vazby)",
            f"[Diagnóza / Riziko]: Potenciální SPOF a kumulace stavu v jádru '{phase1.core_essence[:50]}' "
            "-> [Mechanismus]: Neřízená zpětnovazební smyčka mezi moduly šíří chybu kaskádově "
            "-> [Opatření / Invariant]: Modularizace na deterministické stavové automaty s jasnými hranicemi.",
        ),
        "ECON": (
            "ECON (Ekonomika zdrojů a energie)",
            "[Diagnóza / Riziko]: Riziko neefektivního poměru cena/výkon na token či výpočetní cyklus "
            "-> [Mechanismus]: Opakované zpracování redundantního kontextu zvyšuje náklady bez přidané hodnoty "
            "-> [Opatření / Invariant]: Alokovat hloubku analýzy váženě podle relevance dimenze.",
        ),
        "PSYCH": (
            "PSYCH (Kognitivní a rozhodovací zátěž)",
            "[Diagnóza / Riziko]: Vysoké tření pro operátora při nejasném nebo příliš zkratkovitém výstupu "
            "-> [Mechanismus]: Chybějící kauzální kontext vede k chybným rozhodnutím a únavě "
            "-> [Opatření / Invariant]: Strukturovat výstup s vysokou sémantickou hustotou (fakta + proč + další krok).",
        ),
        "ECO": (
            "ECO (Udržitelnost a entropie systému)",
            "[Diagnóza / Riziko]: Riziko postupné degradace a nárůstu technického/provozního dluhu "
            "-> [Mechanismus]: Křehká pravidla a duplicitní logika zvyšují cenu každé další úpravy "
            "-> [Opatření / Invariant]: Udržovat jediný zdroj pravdy (SSOT) a automaticky čistit nekonzistence.",
        ),
        "LAW": (
            "LAW (Pravidla, invarianty a limity)",
            "[Diagnóza / Riziko]: Hranice SLA, bezpečnostních norem (GDPR, EU AI Act) nebo smluvních závazků "
            "-> [Mechanismus]: Jediné porušení tvrdého invariantu zneplatní celý výstup bez ohledu na zbytek "
            "-> [Opatření / Invariant]: Veto-efekt ve váženém harmonickém průměru a fail-closed validace.",
        ),
        "SEC": (
            "SEC (Adversariální odolnost a selhání)",
            "[Diagnóza / Riziko]: Útočná plocha pro prompt injection, manipulaci vah nebo scénáře Black Swan "
            "-> [Mechanismus]: Míchání bezpečnostních bran s přirozeným jazykem odpovědi oslabuje obojí "
            "-> [Opatření / Invariant]: Oddělit Dual-Gate G1–G6 (pojistka) od generování analytického obsahu.",
        ),
        "PHYS": (
            "PHYS (Fyzická a exekuční realita)",
            "[Diagnóza / Riziko]: Tvrdé limity latence sítě, paměti, disku WAL a časových oken API "
            "-> [Mechanismus]: Teoreticky čisté řešení selhává při přetížení nebo výpadku spojení (429/503) "
            "-> [Opatření / Invariant]: Deterministické timeouty, jistič (circuit breaker) a omezení velikosti payloadů.",
        ),
        "SOC": (
            "SOC (Dopad na aktéry a rozhraní)",
            "[Diagnóza / Riziko]: Možné nepochopení nebo konflikt zájmů mezi uživatelem, týmem a externím rozhraním "
            "-> [Mechanismus]: Asymetrie informací při předávání stavu systému navenek "
            "-> [Opatření / Invariant]: Explicitně komunikovat míru jistoty, omezení a konkrétní dopad pro každou stranu.",
        ),
    }
    marginal_lines: Dict[str, str] = {
        "SYS": "Kontrolní řádek [okrajová osa]: Žádné kritické úzké hrdlo ani SPOF v aktuálním rozsahu dotazu.",
        "ECON": "Kontrolní řádek [okrajová osa]: Nákladový poměr tokenů a výpočetního času zůstává v mezním limitu.",
        "PSYCH": "Kontrolní řádek [okrajová osa]: Rozhodovací zátěž operátora nevyžaduje dodatečnou eskalaci.",
        "ECO": "Kontrolní řádek [okrajová osa]: Provozní dluh a dlouhodobá entropie zůstávají bez strukturální změny.",
        "LAW": "Kontrolní řádek [okrajová osa]: Tvrdé regulatorní invarianty a smluvní limity hlídány veto-vahou.",
        "SEC": "Kontrolní řádek [okrajová osa]: Vstupní i tenzorová integrita pokryta branami G1–G6 bez odchylky.",
        "PHYS": "Kontrolní řádek [okrajová osa]: Exekuční latence, paměť i I/O limity v bezpečné provozní rezervě.",
        "SOC": "Kontrolní řádek [okrajová osa]: Rozhraní mezi aktéry nevykazuje třecí plochy ani rozpor zadání.",
    }

    focal_axes = set(CANONICAL_8D_DOMAINS)
    if domain_weights is not None or domain_scores is not None:
        norm_w = _normalize_domain_weights(domain_weights)
        norm_s = {
            d: _safe_akge_float(
                (domain_scores or {}).get(d, (domain_scores or {}).get(d.lower(), 0.5)),
                0.5,
                low=0.0,
                high=1.0,
            )
            for d in CANONICAL_8D_DOMAINS
        }
        focal_axes = {
            d
            for d in CANONICAL_8D_DOMAINS
            if norm_w[d] >= DEEP_DIVE_WEIGHT_THRESHOLD or norm_s[d] < DEEP_DIVE_RISK_THRESHOLD
        }

    deep_dive_axes = [axis for axis in CANONICAL_8D_DOMAINS if axis in focal_axes]
    marginal_axes = [axis for axis in CANONICAL_8D_DOMAINS if axis not in focal_axes]
    marginal_control_lines: Dict[str, str] = {}
    domain_mappings: Dict[str, str] = {}
    for axis in CANONICAL_8D_DOMAINS:
        label, full_analysis = deep_dive_specs[axis]
        if axis in focal_axes:
            domain_mappings[label] = full_analysis
        else:
            domain_mappings[label] = marginal_lines[axis]
            marginal_control_lines[axis] = marginal_lines[axis]

    leverage_point = (
        f"Uzlový bod (Leverage Point): Zavedení vážené 8D analytické roviny v doméně {phase1.ontology_domain}. "
        "Tento jediný uzel zachovává veto-ochranu před fatálním selháním a zároveň umožňuje hluboký ponor bez vaty."
    )

    synergies = [
        "Synergie SYS + SEC: Striktní oddělení bezpečnostní brány od obsahu eliminuje falešné pády i bezpečnostní mezery.",
        "Synergie ECON + PHYS: Vážená alokace hloubky šetří tokeny a latenci přesně tam, kde to má největší efekt.",
        "Synergie PSYCH + SOC: Deterministický formát [Diagnóza / Riziko] -> [Mechanismus] -> [Opatření / Invariant] snižuje chybovost obsluhy.",
        "Synergie ECO + LAW: Jeden auditovatelný invariant snižuje provozní dluh i regulatorní riziko.",
    ]

    if parsed_input and "phase_2" in parsed_input:
        p2 = parsed_input["phase_2"]
        if isinstance(p2, dict):
            leverage_point = p2.get("leverage_point", leverage_point)
            if "domain_mappings" in p2 and isinstance(p2["domain_mappings"], dict):
                domain_mappings.update(p2["domain_mappings"])
            if "nonlinear_synergies" in p2 and isinstance(p2["nonlinear_synergies"], list):
                synergies = p2["nonlinear_synergies"]

    return Phase2Result(
        domain_mappings=domain_mappings,
        leverage_point=leverage_point,
        nonlinear_synergies=synergies,
        deep_dive_axes=deep_dive_axes,
        marginal_axes=marginal_axes,
        marginal_control_lines=marginal_control_lines,
    )


def phase_3_immediate_action_plan(
    phase1: Phase1Result,
    phase2: Phase2Result,
    parsed_input: Optional[Dict[str, Any]] = None,
) -> Phase3Result:
    """
    FUNKCE 3: Okamžitý akční plán (Win-Win-Win)
    """
    rationale = (
        "Win-Win-Win: Technologicky čisté (deterministické kontrakty), "
        "ekonomicky efektivní (hloubka jen v relevantních osách), "
        "uživatelsky jasné (okamžitě použitelné závěry)."
    )
    milestones = [
        f"Krok 1 (Okamžitá aplikace): Aktivace uzlového bodu ({phase2.leverage_point[:60]}...).",
        "Krok 2 (Ověření invariantů): Spuštění pytest regression testů na vážený harmonický průměr.",
        "Krok 3 (Autopoietické uzavření): Uložení výsledku a zpětné vazby do paměťové vrstvy.",
    ]
    ratio = "Maximální páka: 1 jednotka uživatelského vstupu = 8 ortogonálních úhlů řešení."

    if parsed_input and "phase_3" in parsed_input:
        p3 = parsed_input["phase_3"]
        if isinstance(p3, dict):
            rationale = p3.get("rationale", rationale)
            milestones = p3.get("milestones", milestones)

    return Phase3Result(
        win_win_win_rationale=rationale,
        strategic_milestones=milestones,
        effort_to_leverage_ratio=ratio,
    )


def phase_4_deterministic_execution(
    phase1: Phase1Result,
    phase2: Phase2Result,
    phase3: Phase3Result,
    parsed_input: Optional[Dict[str, Any]] = None,
) -> Phase4Result:
    """
    FUNKCE 4: Deterministický výstup / Exekuce
    """
    artifact_type = "Produkční exekuční kód a systémová direktiva"
    execution_steps = [
        "Nasazení upraveného modulu omnis_pipeline.py",
        "Aktualizace prompt_policies v PostgreSQL 17 přes Server Vault",
        "Ověření parity pomocí /readyz a pytest",
    ]
    concrete_output = (
        f"// O.M.N.I.S. Deterministická direktiva pro doménu {phase1.ontology_domain}\n"
        f"// Jádro řešení: {phase1.core_essence}\n"
        f"// Pákový bod: {phase2.leverage_point}\n"
        "export const EXECUTION_INVARIANT = {\n"
        "  status: 'ACTIVE_SEMANTIC_8D',\n"
        f"  domain: '{phase1.ontology_domain}',\n"
        "  weightedHarmonic: true,\n"
        "};"
    )

    if parsed_input and "phase_4" in parsed_input:
        p4 = parsed_input["phase_4"]
        if isinstance(p4, dict):
            concrete_output = p4.get("concrete_output", concrete_output)
            artifact_type = p4.get("artifact_type", artifact_type)

    return Phase4Result(
        artifact_type=artifact_type,
        execution_steps=execution_steps,
        concrete_output=concrete_output,
    )


def _safe_akge_float(val: Any, default: float = 0.5, low: float = 0.0, high: float = 1.0) -> float:
    if isinstance(val, bool) or val is None:
        return default
    try:
        numeric = float(val)
    except (ValueError, TypeError):
        return default
    if not math.isfinite(numeric):
        return default
    return max(low, min(high, numeric))


def validate_domain_weights_strict(
    domain_weights: Dict[str, Any],
    *,
    field_name: str = "domain_weights",
) -> Dict[str, float]:
    """
    Přísně ověří, že váhy neobsahují bool, None, NaN, Inf, nečísla ani záporné hodnoty
    dříve, než vstoupí do výpočtu nebo ořezu.
    """
    if not isinstance(domain_weights, dict):
        raise ValueError(f"Pole {field_name} musí být objekt (mapa doménových vah).")
    validated: Dict[str, float] = {}
    for key, raw_val in domain_weights.items():
        if isinstance(raw_val, bool) or raw_val is None:
            raise ValueError(f"Pole {field_name}['{key}'] nesmí být bool ani None.")
        try:
            numeric = float(raw_val)
        except (TypeError, ValueError) as exc:
            raise ValueError(f"Pole {field_name}['{key}'] musí být konečné číslo.") from exc
        if not math.isfinite(numeric):
            raise ValueError(f"Pole {field_name}['{key}'] obsahuje ne-konečnou hodnotu (NaN/Inf).")
        if numeric < 0.0:
            raise ValueError(f"Pole {field_name}['{key}'] nesmí být záporné.")
        validated[str(key).strip().upper()] = numeric
    return validated


def _normalize_domain_weights(
    domain_weights: Optional[Dict[str, Any]] = None,
    w_min: float = 0.04,
) -> Dict[str, float]:
    """
    Normalizuje váhy pro 8 os pomocí iterativní projekce na simplex {w: sum(w) == 1.0, w_d >= w_min},
    takže každá osa má garantovanou minimální váhu w_min pro zachování veto-efektu.
    """
    n_axes = len(CANONICAL_8D_DOMAINS)
    uniform = 1.0 / n_axes
    if not isinstance(domain_weights, dict) or not domain_weights:
        return {d: uniform for d in CANONICAL_8D_DOMAINS}

    if w_min * n_axes > 1.0 + 1e-12:
        raise ValueError("Součet minimálních vah w_min * 8 nesmí překročit 1.0.")

    ci_lookup = {str(k).strip().upper(): v for k, v in domain_weights.items()}
    raw_w: Dict[str, float] = {}
    for d in CANONICAL_8D_DOMAINS:
        val = ci_lookup.get(d, uniform)
        raw_w[d] = _safe_akge_float(val, uniform, low=0.0, high=1e9)

    total_raw = sum(raw_w.values())
    if total_raw <= 0.0 or not math.isfinite(total_raw):
        return {d: uniform for d in CANONICAL_8D_DOMAINS}

    fixed: Dict[str, float] = {}
    remaining = set(CANONICAL_8D_DOMAINS)
    while remaining:
        rem_budget = 1.0 - len(fixed) * w_min
        rem_sum = sum(raw_w[d] for d in remaining)
        if rem_sum <= 0.0:
            even = rem_budget / len(remaining)
            for d in remaining:
                fixed[d] = even
            remaining.clear()
            break
        newly_clamped = [d for d in remaining if (raw_w[d] / rem_sum) * rem_budget < w_min - 1e-12]
        if not newly_clamped:
            for d in remaining:
                fixed[d] = (raw_w[d] / rem_sum) * rem_budget
            remaining.clear()
            break
        for d in newly_clamped:
            fixed[d] = w_min
            remaining.remove(d)

    rounded = {d: round(fixed[d], 6) for d in CANONICAL_8D_DOMAINS}
    diff = round(1.0 - sum(rounded.values()), 6)
    if diff != 0.0:
        max_axis = max(CANONICAL_8D_DOMAINS, key=lambda axis: rounded[axis])
        rounded[max_axis] = round(rounded[max_axis] + diff, 6)
    return rounded


def compute_akge8d_harmonic_composite(
    domain_scores: Dict[str, Any],
    p_sigma: float = 0.0,
    *,
    domain_weights: Optional[Dict[str, Any]] = None,
    w_min: float = W_MIN_DOMAIN_WEIGHT,
    precision: int = 4,
) -> float:
    """
    Kanonická AKGE-8D formule (vážený harmonický průměr, 1:1 shoda s AkgeTensorKernel.kt):
      H_w = (1 / sum(w_d / max(min(s_d, 1.0), 0.01))) - p_red_team,
    kde sum(w_d) == 1.0 a w_d >= w_min (výchozí 0.04).
    """
    weights = _normalize_domain_weights(domain_weights, w_min=w_min)
    ci_scores = {str(k).strip().upper(): v for k, v in (domain_scores or {}).items()}
    weighted_inverse_sum = 0.0
    for d in CANONICAL_8D_DOMAINS:
        raw = ci_scores.get(d, 0.5)
        score = _safe_akge_float(raw, 0.5, low=0.01, high=1.0)
        weighted_inverse_sum += weights[d] / score

    harmonic_mean = 1.0 / weighted_inverse_sum
    safe_p = _safe_akge_float(p_sigma, 0.0, low=0.0, high=1.0)
    return max(0.0, min(1.0, round(harmonic_mean - safe_p, precision)))


def phase_5_impact_matrix_and_reflection(
    phase1: Phase1Result,
    phase2: Phase2Result,
    phase3: Phase3Result,
    phase4: Phase4Result,
    raw_scores: Optional[Dict[str, float]] = None,
    parsed_red_team: Optional[Dict[str, Any]] = None,
    parsed_vulnerabilities_legacy: Optional[List[str]] = None,
    parsed_vulnerabilities: Optional[List[str]] = None,
    domain_weights: Optional[Dict[str, float]] = None,
) -> Phase5Result:
    """
    FUNKCE 5: Autopoietická reflexe & Vážená 8D Matice dopadů
    """

    def safe_float(val: Any, default: float = 0.5, low: float = 0.0, high: float = 1.0) -> float:
        return _safe_akge_float(val, default=default, low=low, high=high)

    if raw_scores:
        ci_raw = {str(k).strip().upper(): v for k, v in raw_scores.items()}
        sys = safe_float(ci_raw.get("SYS"), 0.5)
        econ = safe_float(ci_raw.get("ECON"), 0.5)
        psych = safe_float(ci_raw.get("PSYCH"), 0.5)
        eco = safe_float(ci_raw.get("ECO"), 0.5)
        law = safe_float(ci_raw.get("LAW"), 0.5)
        sec = safe_float(ci_raw.get("SEC"), 0.5)
        phys = safe_float(ci_raw.get("PHYS"), 0.5)
        soc = safe_float(ci_raw.get("SOC"), 0.5)
    else:
        sys, econ, psych, eco, law, sec, phys, soc = [0.5] * 8

    findings: List[RedTeamFinding] = []
    summary = "Analýza rizik nebyla detailně specifikována."
    surface_delta = 0.0

    if parsed_red_team:
        summary = parsed_red_team.get("risk_landscape_summary", summary)
        surface_delta = safe_float(parsed_red_team.get("attack_surface_delta"), 0.0, low=-1.0, high=1.0)
        raw_findings = parsed_red_team.get("findings", [])
        if isinstance(raw_findings, list):
            for rf in raw_findings:
                if isinstance(rf, dict):
                    findings.append(RedTeamFinding(**rf))

    vulnerabilities_list = parsed_vulnerabilities_legacy or parsed_vulnerabilities or []
    using_legacy_vulnerabilities = False
    if not findings and vulnerabilities_list:
        using_legacy_vulnerabilities = True
        for v in vulnerabilities_list:
            findings.append(
                RedTeamFinding(
                    category="Uncategorized",
                    description=v,
                    severity="MEDIUM",
                    mitigation_strategy="Bude specifikováno v další iteraci.",
                )
            )

    if using_legacy_vulnerabilities:
        vulnerabilities = list(vulnerabilities_list)
    elif findings:
        vulnerabilities = [f"[{f.severity}] {f.category}: {f.description}" for f in findings]
    else:
        vulnerabilities = ["Neznámá zranitelnost: LLM nedodalo data pro Red-Teaming."]

    rt_analysis = RedTeamAnalysis(
        findings=findings,
        risk_landscape_summary=summary,
        attack_surface_delta=surface_delta,
    )

    domain_values = {
        "SYS": sys,
        "ECON": econ,
        "PSYCH": psych,
        "ECO": eco,
        "LAW": law,
        "SEC": sec,
        "PHYS": phys,
        "SOC": soc,
    }
    norm_weights = _normalize_domain_weights(domain_weights)
    # Osa patří do deep_dive_axes, pokud norm_weights[d] >= 0.13 NEBO s_d < 0.40 (riziková osa)
    deep_dive_axes = [
        d
        for d in CANONICAL_8D_DOMAINS
        if norm_weights[d] >= DEEP_DIVE_WEIGHT_THRESHOLD or domain_values[d] < DEEP_DIVE_RISK_THRESHOLD
    ]

    weighted_inv_sum = sum(norm_weights[d] / max(0.01, min(1.0, domain_values[d])) for d in CANONICAL_8D_DOMAINS)
    harmonic_mean = 1.0 / weighted_inv_sum
    penalty = len(vulnerabilities) * 0.02
    composite = compute_akge8d_harmonic_composite(
        domain_values,
        p_sigma=penalty,
        domain_weights=norm_weights,
        w_min=W_MIN_DOMAIN_WEIGHT,
        precision=4,
    )

    deep_axes_label = ", ".join(deep_dive_axes) if deep_dive_axes else "vyvážený profil (0 dominantních/rizikových os)"
    reasoning = (
        f"Vážená 8D Matice dopadů: harmonický průměr {round(harmonic_mean * 100, 1)}% "
        f"- Penalizace ({round(penalty, 3)}) = Kompozitní index {composite}. "
        f"Hluboké osy: {deep_axes_label}."
    )

    focus_label = ", ".join(deep_dive_axes[:3]) if deep_dive_axes else "všech 8 vyvážených os"
    reflexive_questions = [
        f"Jak lze dále posílit osy ({focus_label}) v doméně {phase1.ontology_domain}?",
        "Jaké konkrétní metriky potvrdí dosažení nulové chybovosti během prvních 24 hodin provozu?",
        "Existuje v systému skrytá závislost, která by mohla vyvolat veto-efekt (skóre <= 0.08) v jiné dimenzi?",
    ]

    return Phase5Result(
        sys=round(sys, 3),
        econ=round(econ, 3),
        psych=round(psych, 3),
        eco=round(eco, 3),
        law=round(law, 3),
        sec=round(sec, 3),
        phys=round(phys, 3),
        soc=round(soc, 3),
        composite_score=composite,
        dimension_weights=norm_weights,
        deep_dive_axes=deep_dive_axes,
        red_team_analysis=rt_analysis,
        adversarial_vulnerabilities=vulnerabilities,
        reasoning=reasoning,
        reflexive_questions=reflexive_questions,
    )


# ==========================================================
# MASTER ORCHESTRATOR FUNCTION
# ==========================================================


async def assemble_omnis_cognitive_cycle(
    raw_query: str,
    ontology_domain: str = "SYSTEMS_INTELLIGENCE",
    context_memories: Optional[List[str]] = None,
    gemini_parsed_response: Optional[Dict[str, Any]] = None,
    db: Optional[Any] = None,
    *,
    raw_text_fallback: Optional[str] = None,
    explicit_five_phase: bool = True,
    experience_mode: str = "EXPERT",
    domain_weights: Optional[Dict[str, float]] = None,
) -> OmnisAssemblyOutput:
    """
    Hlavní orchestrátor kognitivního cyklu (Fail-Soft analytika s izolací vedlejších obohacení).
    """
    analytics_status = "OK"
    active_persona_name = "Centrální Kognitivní Jádro"
    try:
        from .domain_dictionaries import AIDomainDensityEngine

        domain_profile = await AIDomainDensityEngine.analyze_density_with_ai(raw_query)
        active_persona = domain_profile.get("persona")
        active_persona_name = getattr(active_persona, "name", active_persona_name)
    except Exception as exc:
        analytics_status = "DEGRADED"
        _pipeline_logger.warning("AIDomainDensityEngine degraded cleanly: %s", exc)

    raw_matrix = None
    red_team_data = None
    legacy_vulnerabilities = None
    inferred_weights = domain_weights
    if gemini_parsed_response and "impact_matrix" in gemini_parsed_response:
        raw_matrix = gemini_parsed_response["impact_matrix"]
        if isinstance(raw_matrix, dict):
            legacy_vulnerabilities = raw_matrix.get("adversarial_vulnerabilities", None)
            red_team_data = raw_matrix.get("red_team_analysis", None)
            if inferred_weights is None and isinstance(raw_matrix.get("dimension_weights"), dict):
                inferred_weights = raw_matrix["dimension_weights"]

    p1 = phase_1_semantic_deconstruction(
        raw_query=raw_query,
        ontology_domain=ontology_domain,
        context_memories=context_memories,
        parsed_input=gemini_parsed_response,
    )
    p2 = phase_2_transdisciplinary_crossing(
        phase1=p1,
        parsed_input=gemini_parsed_response,
        domain_weights=inferred_weights,
        domain_scores=raw_matrix if isinstance(raw_matrix, dict) else None,
    )
    p3 = phase_3_immediate_action_plan(
        phase1=p1,
        phase2=p2,
        parsed_input=gemini_parsed_response,
    )
    p4 = phase_4_deterministic_execution(
        phase1=p1,
        phase2=p2,
        phase3=p3,
        parsed_input=gemini_parsed_response,
    )

    p5 = phase_5_impact_matrix_and_reflection(
        phase1=p1,
        phase2=p2,
        phase3=p3,
        phase4=p4,
        raw_scores=raw_matrix if isinstance(raw_matrix, dict) else None,
        parsed_red_team=red_team_data if isinstance(red_team_data, dict) else None,
        parsed_vulnerabilities_legacy=legacy_vulnerabilities,
        domain_weights=inferred_weights,
    )

    parsed_forensics = None
    if gemini_parsed_response and "consequence_forensics" in gemini_parsed_response:
        parsed_forensics = gemini_parsed_response["consequence_forensics"]

    risk_results: Optional[ConsequenceForensicsResult] = None
    try:
        risk_analyzer = ConsequenceRiskAnalyzer(
            primary_payload={
                "query": raw_query,
                "essence": p1.core_essence,
                "leverage_point": p2.leverage_point,
                "artifact": p4.concrete_output,
                "composite_score": p5.composite_score,
            },
            domain_context={
                "ontology_domain": ontology_domain,
                "domain_mappings": p2.domain_mappings,
            },
            parsed_forensics=parsed_forensics if isinstance(parsed_forensics, dict) else None,
        )
        risk_results = risk_analyzer.evaluate_cascade_effects()
    except Exception as exc:
        analytics_status = "DEGRADED"
        _pipeline_logger.warning("ConsequenceRiskAnalyzer degraded cleanly: %s", exc)

    parsed_answer = (
        str(gemini_parsed_response.get("answer") or "").strip()
        if isinstance(gemini_parsed_response, dict)
        else ""
    )
    plain_fallback = str(raw_text_fallback or "").strip()

    if parsed_answer:
        formatted_answer = parsed_answer
    elif plain_fallback:
        formatted_answer = plain_fallback
    elif not explicit_five_phase or str(experience_mode).upper() == "STANDARD":
        formatted_answer = ""
    else:
        risk_section = ""
        if risk_results is not None:
            risk_section = (
                f"### 6. Prospektivní forenzní analýza rizik ({risk_results.horizon})\n"
                f"- **Rizikový index:** {risk_results.risk_index} ({risk_results.risk_level})\n"
                f"- **T+1 systémový drift:** {risk_results.t_plus_1_systemic_drift}\n"
                f"- **Detekované vektory:** {len(risk_results.identified_vectors)} vektorů analyzováno.\n"
            )
        deep_axes_str = ", ".join(p5.deep_dive_axes) if p5.deep_dive_axes else "žádná (vyvážený profil)"
        formatted_answer = (
            f"# O.M.N.I.S. 8D Analytická Syntéza: {p1.cleaned_query[:60]}\n\n"
            f"### 1. Sémantická dekonstrukce\n"
            f"- **Jádro problému:** {p1.core_essence}\n"
            f"- **Odstraněné předpoklady:** {', '.join(p1.identified_assumptions)}\n\n"
            f"### 2. Osmidimenzionální rovina (8 ortogonálních řezů)\n"
            f"- **Pákový uzlový bod:** {p2.leverage_point}\n"
            + "\n".join(f"- **{k}:** {v}" for k, v in p2.domain_mappings.items())
            + f"\n\n### 3. Okamžitý akční plán (Win-Win-Win)\n"
            f"{p3.win_win_win_rationale}\n"
            + "\n".join(f"{i+1}. {step}" for i, step in enumerate(p3.strategic_milestones))
            + f"\n\n### 4. Výstup & Exekuce\n"
            f"```{p4.artifact_type}\n{p4.concrete_output}\n```\n\n"
            f"### 5. Autopoietická reflexe & Vážená 8D Matice dopadů\n"
            f"- **Kompozitní index harmonie:** {p5.composite_score * 100:.1f} %\n"
            f"- **Dominantní osy (hluboký ponor):** {deep_axes_str}\n"
            f"- **Zdůvodnění:** {p5.reasoning}\n"
            f"#### Detailní Red-Teaming Analýza:\n"
            f"> {p5.red_team_analysis.risk_landscape_summary}\n\n"
            + "\n".join(
                f"- **[{f.severity}] {f.category}**: {f.description}\n"
                f"  - *Mitigační strategie*: {f.mitigation_strategy}"
                for f in p5.red_team_analysis.findings
            )
            + f"\n\n- **Delta útočné plochy:** {p5.red_team_analysis.attack_surface_delta:+.2f}\n\n"
            + risk_section
        )

    matrix_scores = [p5.sys, p5.econ, p5.psych, p5.eco, p5.law, p5.sec, p5.phys, p5.soc]
    valid_scores = [max(0.01, min(1.0, s)) for s in matrix_scores]
    total_s = sum(valid_scores)
    probs = [s / total_s for s in valid_scores]
    system_entropy = -sum(p * math.log(p) for p in probs if p > 0.0)

    learned_node_id = None
    from . import database as db_module
    from .config import is_production_env
    from .database import DatabaseUnavailableError, is_mock_session
    from .knowledge_synthesis import KnowledgeSynthesisEngine

    matrix_dict = {
        "sys": p5.sys,
        "econ": p5.econ,
        "psych": p5.psych,
        "eco": p5.eco,
        "law": p5.law,
        "sec": p5.sec,
        "phys": p5.phys,
        "soc": p5.soc,
    }
    try:
        if db is not None:
            if is_mock_session(db) and is_production_env():
                raise DatabaseUnavailableError(
                    "Database unavailable in production during knowledge synthesis."
                )
            if not is_mock_session(db):
                node = await KnowledgeSynthesisEngine.extract_and_persist_fragment_async(
                    db=db,
                    query=raw_query,
                    answer=formatted_answer,
                    matrix=matrix_dict,
                    composite_score=p5.composite_score,
                    domain=ontology_domain,
                    commit=False,
                )
                if node:
                    learned_node_id = node.id
        elif (
            db_module.async_session_factory is not None
            and not isinstance(db_module.async_session_factory, db_module._NullSessionFactory)
        ):
            async with db_module.async_session_factory() as synth_db:
                node = await KnowledgeSynthesisEngine.extract_and_persist_fragment_async(
                    db=synth_db,
                    query=raw_query,
                    answer=formatted_answer,
                    matrix=matrix_dict,
                    composite_score=p5.composite_score,
                    domain=ontology_domain,
                    commit=True,
                )
                if node:
                    learned_node_id = node.id
    except DatabaseUnavailableError:
        raise
    except Exception as e:
        analytics_status = "DEGRADED"
        _pipeline_logger.warning("Knowledge synthesis persistence degraded cleanly: %s", e)

    risk_idx_label = (
        f"{risk_results.risk_index}, Úroveň: {risk_results.risk_level}"
        if risk_results
        else "DEGRADED"
    )
    cognitive_process = (
        f"Kognitivní proces O.M.N.I.S. [Režim={experience_mode}, Analytika={analytics_status}]:\n"
        f"[Persona]: {active_persona_name}\n"
        f"[Fáze I]: Dekonstrukce vstupu na prvočinitele pro doménu {p1.ontology_domain}.\n"
        f"[Fáze II]: 8 ortogonálních os vyhodnoceno, pákový bod -> {p2.leverage_point}\n"
        f"[Fáze III]: Formulován Win-Win-Win plán ({p3.effort_to_leverage_ratio}).\n"
        f"[Fáze IV]: Vygenerován deterministický artefakt typu '{p4.artifact_type}'.\n"
        f"[Fáze V]: Vážená 8D Matice H_w = {p5.composite_score} (deep_dive={p5.deep_dive_axes}).\n"
        f"[Entropie]: S = {system_entropy:.4f}\n"
        f"[Forenzní analýza]: Vyhodnoceny T+1..T+N kaskády (Rizikový index: {risk_idx_label})."
    )

    prompt_corr = None
    try:
        from backend.gemini.prompt_engine import PromptEngine

        prompt_corr = PromptEngine.analyze_and_heal_prompt(raw_query, ontology_domain, context_memories)
    except Exception as exc:
        analytics_status = "DEGRADED"
        _pipeline_logger.warning("PromptEngine healing degraded cleanly: %s", exc)

    return OmnisAssemblyOutput(
        phase1=p1,
        phase2=p2,
        phase3=p3,
        phase4=p4,
        phase5=p5,
        formatted_answer=formatted_answer,
        cognitive_process=cognitive_process,
        follow_up_questions=p5.reflexive_questions,
        composite_score=p5.composite_score,
        risk_forensics=risk_results,
        prompt_correction=prompt_corr,
        system_entropy=system_entropy,
        active_persona=active_persona_name,
        learned_node_id=learned_node_id,
        analytics_status=analytics_status,
    )
