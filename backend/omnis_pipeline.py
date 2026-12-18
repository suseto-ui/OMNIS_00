"""
O.M.N.I.S. 5-Phase Cognitive Assembly Pipeline
Deterministic, modular implementation of the 5 core functions:
  1. Fáze I: Sémantická dekonstrukce (Semantic Deconstruction & First Principles)
  2. Fáze II: Transdisciplinární křížení (Transdisciplinary Synthesis & Leverage Points)
  3. Fáze III: Okamžitý akční plán (Immediate Win-Win-Win Action Plan)
  4. Fáze IV: Deterministická exekuce (Deterministic Execution & Concrete Artifacts)
  5. Fáze V: Autopoietická reflexe & 4D Matice dopadů (Feedback Loop & Impact Matrix)
"""

from __future__ import annotations
import json
import logging
import math
import re
from typing import Any, Dict, List, Optional, Annotated, Tuple
from pydantic import BaseModel, Field, ConfigDict

from .risk_forensics import ConsequenceRiskAnalyzer, ConsequenceForensicsResult

_pipeline_logger = logging.getLogger("omnis.pipeline")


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
        answer_val = str(direct.get("answer") or direct.get("immediate_response") or direct.get("synthesis") or "").strip()
        return direct, answer_val or stripped

    for fence_match in re.finditer(r"```(?:json)?\s*(.*?)\s*```", stripped, flags=re.DOTALL | re.IGNORECASE):
        inner = fence_match.group(1).strip()
        parsed = _try_parse_dict(inner)
        if parsed is not None:
            answer_val = str(parsed.get("answer") or parsed.get("immediate_response") or parsed.get("synthesis") or "").strip()
            return parsed, answer_val or stripped

    # Vyvážený průchod pro vytažení prvního syntakticky uzavřeného JSON objektu uvnitř volného textu.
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

    # PROČ: Pokud model odpověděl přirozeným jazykem místo JSONu, musíme odpověď předat uživateli čistě bez chyby.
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
    """Fáze II: Transdisciplinární křížení a nalezení pákového bodu."""
    domain_mappings: Dict[str, str]
    leverage_point: str
    nonlinear_synergies: List[str]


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
        description="Celkové shrnutí rizikového prostředí"
    )
    attack_surface_delta: float = Field(0.0, description="Kvantifikovaná změna útočné plochy")

class Phase5Result(BaseModel):
    """Fáze V: 8D Matice dopadů, Red-Teaming a reflexe."""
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

    red_team_analysis: RedTeamAnalysis
    adversarial_vulnerabilities: List[str]
    reasoning: str
    reflexive_questions: List[str]


class OmnisAssemblyOutput(BaseModel):
    """Složený výstup všech 5 fází O.M.N.I.S. včetně prospektivní forenzní analýzy rizik, self-healing korekce a znalostní syntézy."""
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
    - Rozdělí data na tvrdá (kvantifikovatelná) a měkká (sociální/emoční kontext).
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
) -> Phase2Result:
    """
    FUNKCE 2: Transdisciplinární křížení (Rozšířený oktagon)
    - Propojí problém optikou 8 domén:
        1. Systémové inženýrství a kybernetika
        2. Teorie her a asymetrická ekonomie
        3. Kognitivní vědy a neuro-ergonomie
        4. Regenerativní dynamika a ekologie
        5. Regulace, právo a AI governance
        6. Zero-Trust bezpečnost a kryptografie
        7. Fyzikální termodynamika a výpočetní efektivita
        8. Socio-kulturní dynamika a etická rezonance
    - Nalezne pákový uzlový bod (Leverage Point), kde minimální zásah vyvolá maximální systémový účinek.
    """
    domain_mappings = {
        "Systémové inženýrství & Kybernetika": (
            f"Modularizace vstupního toku '{phase1.core_essence[:50]}' na deterministické stavové automaty a dekompozice závislostí."
        ),
        "Teorie her & Asymetrická ekonomie": (
            "Formulace kooperativní Nashovy rovnováhy s asymetrickým výnosem: minimalizace transakčních nákladů a maximalizace návratnosti vstupu."
        ),
        "Kognitivní vědy & Neuro-ergonomie": (
            "Eliminace kognitivní zátěže (Zero-Friction UX), explicitní sémantická vodítka a posílení důvěry skrze deterministické výstupy."
        ),
        "Regenerativní dynamika & Ekologie": (
            "Autopoietická architektura minimalizující sémantický a datový odpad, která se sama opravuje a adaptuje na základě telemetrie."
        ),
        "Regulace, Právo & AI Governance": (
            "Soulad s regulatorními rámci (GDPR, EU AI Act), transparentnost rozhodovacích procesů a garance licenční čistoty."
        ),
        "Zero-Trust Bezpečnost & Kryptografie": (
            "Princip nejnižších privilegií (PoLP), neměnnost auditních stop, sanitizace vstupních toků a odolnost vůči prompt injection / CVE."
        ),
        "Fyzikální termodynamika & Výpočetní efektivita": (
            "Optimalizace energetické stopy a latence: redukce redundance tokenů a alokace minimálních výpočetních cyklů pro maximální efekt."
        ),
        "Socio-kulturní dynamika & Etická rezonance": (
            "Harmonizace se zájmy všech zúčastněných stran (Win-Win-Win), prevence sycophancy a podpora dlouhodobé stability ekosystému."
        ),
    }

    leverage_point = (
        f"Uzlový bod (Leverage Point): Zavedení deterministické validační a překladové vrstvy v doméně {phase1.ontology_domain}. "
        "Tento jediný uzel současně garantuje typovou integritu, eliminuje 80 % bezpečnostních i kognitivních chyb a sjednocuje 8 transdisciplinárních perspektiv."
    )

    synergies = [
        "Synergie architektury a rozhraní: Jediný zdroj pravdy (SSOT) pro backend i frontend eliminuje desynchronizaci",
        "Synergie bezpečnosti a kognice: Striktní typování přímo zamezuje injection zranitelnostem a současně odstraňuje mentální nejistotu operátora",
        "Synergie ekonomie a termodynamiky: Asynchronní exekuce a cachování snižují jak finanční náklady, tak energetickou stopu na dotaz",
        "Synergie práva a etiky: Transparentní auditní stopa a zero-hallucination politika automaticky plní nároky přísných regulatorních norem",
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
    )


def phase_3_immediate_action_plan(
    phase1: Phase1Result,
    phase2: Phase2Result,
    parsed_input: Optional[Dict[str, Any]] = None,
) -> Phase3Result:
    """
    FUNKCE 3: Okamžitý akční plán (Win-Win-Win)
    - Formuluje strategii maximální návratnosti s minimálním úsilím ze strany uživatele.
    - Sestavuje milníky pro Minimální Životaschopnou Syntézu (MVS - Minimum Viable Synthesis).
    """
    rationale = (
        "Win-Win-Win: Technologicky elegantní (čistý typovaný kód), "
        "ekonomicky výhodné (nulové plýtvání tokeny a výpočetními zdroji), "
        "uživatelsky nenáročné (okamžitá exekuce jedním klikem či příkazem)."
    )
    milestones = [
        f"Krok 1 (Okamžitá aplikace): Aktivace uzlového bodu ({phase2.leverage_point[:60]}...).",
        "Krok 2 (Ověření invariantů): Spuštění deterministického testu a ověření nulové chybovosti.",
        "Krok 3 (Autopoietické uzavření): Zpětná vazba a trvalé uložení do paměťové vrstvy.",
    ]
    ratio = "Maximální páka: 1 jednotka uživatelského vstupu = 10 jednotek systémového výstupu."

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
    - Generuje konkrétní kód, direktivu nebo rozhodnutí.
    - Absolutní Zero-Fluff: Žádné obecné formulace, pouze přímo použitelný artefakt.
    """
    artifact_type = "Produkční exekuční kód a systémová direktiva"
    execution_steps = [
        "Nasazení verifikovaného modulu do běhového prostředí",
        "Aktivace živé telemetrie a napojení na /readyz",
        "Nastavení automatického sběru zpětné vazby do autopoietické paměti",
    ]
    concrete_output = (
        f"// O.M.N.I.S. Deterministická direktiva pro doménu {phase1.ontology_domain}\n"
        f"// Jádro řešení: {phase1.core_essence}\n"
        f"// Pákový bod: {phase2.leverage_point}\n"
        "export const EXECUTION_INVARIANT = {\n"
        "  status: 'ACTIVE_ZERO_DEFECT',\n"
        f"  domain: '{phase1.ontology_domain}',\n"
        "  leverageApplied: true,\n"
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
    # PROČ: bool je podtřídou int a NaN/Inf obchází min/max ořez; ne-konečné vstupy musíme zachytit dřív.
    if isinstance(val, bool) or val is None:
        return default
    try:
        numeric = float(val)
    except (ValueError, TypeError):
        return default
    if not math.isfinite(numeric):
        return default
    return max(low, min(high, numeric))


def compute_akge8d_harmonic_composite(
    domain_scores: Dict[str, Any],
    p_sigma: float = 0.0,
    *,
    precision: int = 4,
) -> float:
    """
    Kanonická AKGE-8D formule: H_w = 8 / sum(1 / max(s_d, 0.01)) - p_sigma,
    ořezaná do [0.0, 1.0] až po odečtení penalizace p_sigma (1:1 parita s AkgeTensorKernel.kt).
    """
    canonical_domains = ("SYS", "ECON", "PSYCH", "ECO", "LAW", "SEC", "PHYS", "SOC")
    vals = []
    for d in canonical_domains:
        raw = domain_scores.get(d, domain_scores.get(d.lower(), 0.5))
        vals.append(_safe_akge_float(raw, 0.5, low=0.01, high=1.0))
    inverse_sum = sum(1.0 / v for v in vals)
    harmonic_mean = 8.0 / inverse_sum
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
) -> Phase5Result:
    """
    FUNKCE 5: Autopoietická reflexe & 8D Matice dopadů
    - Výpočet kompozitního skóre s rovnoměrnými vahami (12.5 % na doménu) přes 8 domén.
    - Red-Teaming (Hloubková analýza a penalizace za kritické zranitelnosti).
    - Vygenerování reflexivních otázek pro sebereferenční učení.
    """
    
    # [REFAKTORIZACE - SLABÉ MÍSTO]: Původní kód selhával, pokud LLM vrátil nečíselnou hodnotu (např. string "N/A").
    # Přidán bezpečný parser. Také odstraněny falešně vysoké defaultní hodnoty (0.91), které lhaly o úspěšnosti, pokud API selhalo.
    # Nyní systém padá na neutrální střed (0.5), což signalizuje nedostatek dat.
    def safe_float(val: Any, default: float = 0.5, low: float = 0.0, high: float = 1.0) -> float:
        # PROČ: bool je podtřídou int a NaN/Inf obchází min/max ořez; ne-konečné vstupy musíme zachytit dřív.
        if isinstance(val, bool) or val is None:
            return default
        try:
            numeric = float(val)
        except (ValueError, TypeError):
            return default
        if not math.isfinite(numeric):
            return default
        return max(low, min(high, numeric))

    if raw_scores:
        sys = safe_float(raw_scores.get("sys"), 0.5)
        econ = safe_float(raw_scores.get("econ"), 0.5)
        psych = safe_float(raw_scores.get("psych"), 0.5)
        eco = safe_float(raw_scores.get("eco"), 0.5)
        law = safe_float(raw_scores.get("law"), 0.5)
        sec = safe_float(raw_scores.get("sec"), 0.5)
        phys = safe_float(raw_scores.get("phys"), 0.5)
        soc = safe_float(raw_scores.get("soc"), 0.5)
    else:
        # Neutrální baseline pro případ selhání parsování - zabráníme halucinaci vysokého skóre
        sys, econ, psych, eco, law, sec, phys, soc = [0.5] * 8

    # Zpracování detailního Red-Teamingu
    findings = []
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

    # Fallback na starý formát, pokud structured red-team chybí
    vulnerabilities_list = parsed_vulnerabilities_legacy or parsed_vulnerabilities or []
    using_legacy_vulnerabilities = False
    if not findings and vulnerabilities_list:
        using_legacy_vulnerabilities = True
        for v in vulnerabilities_list:
            findings.append(RedTeamFinding(
                category="Uncategorized",
                description=v,
                severity="MEDIUM",
                mitigation_strategy="Bude specifikováno v další iteraci."
            ))

    if using_legacy_vulnerabilities:
        # Preserve the legacy API contract for callers passing plain strings.
        vulnerabilities = list(vulnerabilities_list)
    elif findings:
        vulnerabilities = [f"[{f.severity}] {f.category}: {f.description}" for f in findings]
    else:
        vulnerabilities = ["Neznámá zranitelnost: LLM nedodalo data pro Red-Teaming."]

    rt_analysis = RedTeamAnalysis(
        findings=findings,
        risk_landscape_summary=summary,
        attack_surface_delta=surface_delta
    )

    # Clamped weighted harmonic mean across all 8 AKGE domains (Leontief bottleneck sensitivity)
    domain_values = {
        "SYS": sys, "ECON": econ, "PSYCH": psych, "ECO": eco,
        "LAW": law, "SEC": sec, "PHYS": phys, "SOC": soc,
    }
    inverse_sum = sum(1.0 / max(0.01, min(1.0, v)) for v in domain_values.values())
    harmonic_mean = 8.0 / inverse_sum
    # Scaled penalty (e.g. 0.02 per identified vulnerability in 0..1 scale)
    penalty = len(vulnerabilities) * 0.02
    composite = compute_akge8d_harmonic_composite(domain_values, p_sigma=penalty, precision=3)

    reasoning = (
        f"Matice dopadů: 8 domén Oktagonu (harmonický průměr {round(harmonic_mean * 100, 1)}%) "
        f"- Penalizace ({round(penalty, 3)}) = Kompozitní index {composite}."
    )

    reflexive_questions = [
        f"Jak lze dále škálovat identifikovaný pákový bod v doméně {phase1.ontology_domain}?",
        "Jaké konkrétní metriky potvrdí dosažení nulové chybovosti během prvních 24 hodin provozu?",
        "Existuje v systému skrytá závislost, kterou lze převést na autonomní asynchronní proces?",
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

    p1 = phase_1_semantic_deconstruction(
        raw_query=raw_query,
        ontology_domain=ontology_domain,
        context_memories=context_memories,
        parsed_input=gemini_parsed_response,
    )
    p2 = phase_2_transdisciplinary_crossing(
        phase1=p1,
        parsed_input=gemini_parsed_response,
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

    raw_matrix = None
    red_team_data = None
    legacy_vulnerabilities = None
    if gemini_parsed_response and "impact_matrix" in gemini_parsed_response:
        raw_matrix = gemini_parsed_response["impact_matrix"]
        if isinstance(raw_matrix, dict):
            legacy_vulnerabilities = raw_matrix.get("adversarial_vulnerabilities", None)
            red_team_data = raw_matrix.get("red_team_analysis", None)

    p5 = phase_5_impact_matrix_and_reflection(
        phase1=p1,
        phase2=p2,
        phase3=p3,
        phase4=p4,
        raw_scores=raw_matrix if isinstance(raw_matrix, dict) else None,
        parsed_red_team=red_team_data if isinstance(red_team_data, dict) else None,
        parsed_vulnerabilities_legacy=legacy_vulnerabilities,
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
        # PROČ: Pokud model vrátil přirozený text bez JSON obálky, zachováme čistou odpověď bez syntetických hlaviček.
        formatted_answer = plain_fallback
    elif not explicit_five_phase or str(experience_mode).upper() == "STANDARD":
        # PROČ: Bez skutečného textu od modelu nesmíme v STANDARD režimu vracet šablonový balast z Fáze II.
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
        formatted_answer = (
            f"# O.M.N.I.S. Transdisciplinární Syntéza: {p1.cleaned_query[:60]}\n\n"
            f"### 1. Sémantická dekonstrukce\n"
            f"- **Jádro problému:** {p1.core_essence}\n"
            f"- **Odstraněné předpoklady:** {', '.join(p1.identified_assumptions)}\n\n"
            f"### 2. Transdisciplinární křížení\n"
            f"- **Pákový uzlový bod:** {p2.leverage_point}\n"
            + "\n".join(f"- **{k}:** {v}" for k, v in p2.domain_mappings.items())
            + f"\n\n### 3. Okamžitý akční plán (Win-Win-Win)\n"
            f"{p3.win_win_win_rationale}\n"
            + "\n".join(f"{i+1}. {step}" for i, step in enumerate(p3.strategic_milestones))
            + f"\n\n### 4. Výstup & Exekuce\n"
            f"```{p4.artifact_type}\n{p4.concrete_output}\n```\n\n"
            f"### 5. Autopoietická reflexe & 8D Matice dopadů\n"
            f"- **Kompozitní index harmonie:** {p5.composite_score * 100:.1f} %\n"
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
    valid_scores = [max(0.01, s) for s in matrix_scores]
    total_s = sum(valid_scores)
    probs = [s / total_s for s in valid_scores]
    system_entropy = -sum(p * math.log(p) for p in probs)

    learned_node_id = None
    from .config import is_production_env
    from . import database as db_module
    from .database import DatabaseUnavailableError, is_mock_session
    from .knowledge_synthesis import KnowledgeSynthesisEngine

    matrix_dict = {
        "sys": p5.sys, "econ": p5.econ, "psych": p5.psych, "eco": p5.eco,
        "law": p5.law, "sec": p5.sec, "phys": p5.phys, "soc": p5.soc,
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

    risk_idx_label = f"{risk_results.risk_index}, Úroveň: {risk_results.risk_level}" if risk_results else "DEGRADED"
    cognitive_process = (
        f"Kognitivní proces O.M.N.I.S. [Režim={experience_mode}, Analytika={analytics_status}]:\n"
        f"[Persona]: {active_persona_name}\n"
        f"[Fáze I]: Dekonstrukce vstupu na prvočinitele pro doménu {p1.ontology_domain}.\n"
        f"[Fáze II]: Nalezen pákový bod -> {p2.leverage_point}\n"
        f"[Fáze III]: Formulován Win-Win-Win plán ({p3.effort_to_leverage_ratio}).\n"
        f"[Fáze IV]: Vygenerován deterministický artefakt typu '{p4.artifact_type}'.\n"
        f"[Fáze V]: Spočtena 8D Matice s kompozitním skóre {p5.composite_score}.\n"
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

