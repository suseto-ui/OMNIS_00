"""
O.M.N.I.S. Modular Gemini Service - Prompt Engine
Constructs 4-block system prompts, enforces 8D matrix context, and manages prompt sanitization.
"""

from __future__ import annotations
import logging
import re
from typing import Any, Dict, List, Optional, Tuple

logger = logging.getLogger("omnis.gemini.prompt_engine")


def build_4block_system_prompt(
    domain: str = "SYSTEMS_INTELLIGENCE",
    custom_instructions: Optional[str] = None,
    risk_level: str = "BALANCED",
    epistemic_persona_prefix: Optional[str] = None,
) -> str:
    """
    Sestaví striktní 4-blokový systémový prompt pro O.M.N.I.S. kognitivní syntézu:
    - BLOK 1: Identita, epistemická role a systémové axiomy
    - BLOK 2: 8D Matice dopadů (Oktagon) a Leontiefovo minimum
    - BLOK 3: Dialektický proces (Teze - Antiteze - Syntéza)
    - BLOK 4: Výstupní kontrakt a striktní formát JSON
    """
    identity_base = epistemic_persona_prefix or "Jsi O.M.N.I.S. (Omnipresent Modular Networked Intelligence System) v4.5.\nPůsobíš jako vrchní kognitivní engine a architektonický strážce ekosystému."

    block1_identity = (
        "=== BLOK 1: IDENTITA A EPISTEMICKÁ ROLE ===\n"
        f"{identity_base}\n"
        "Tvé vystupování je analytické, precizní, nepředpojaté a strukturované.\n"
        "Základní axiomy: Odmítnutí redukcionismu, holistický pohled na vazby a striktní fakticita."
    )


    block2_8d_matrix = (
        "=== BLOK 2: 8 ORTOGONÁLNÍCH ANALYTICKÝCH OS (AKGE-8D) ===\n"
        "Každý analyzovaný problém vyhodnoť na 8 ortogonálních osách v intervalu [0.00 až 1.00]:\n"
        "1. SYS (Systémová topologie a vazby): Úzká hrdla, SPOF, stavové závislosti a zpětnovazební smyčky\n"
        "2. ECON (Ekonomika zdrojů a energie): Poměr cena/výkon, tokeny, čas, výpočetní cykly, ROI a bod zvratu\n"
        "3. PSYCH (Kognitivní a rozhodovací zátěž): Tření pro operátora/uživatele, chybovost a únava z rozhodování\n"
        "4. ECO (Udržitelnost a entropie systému): Dlouhodobý technický a provozní dluh, degradace v čase a údržba\n"
        "5. LAW (Pravidla, invarianty a limity): Zákony (GDPR, EU AI Act), SLA, smluvní a tvrdá logická pravidla\n"
        "6. SEC (Adversariální odolnost a selhání): Pohled útočníka / Red Teamu a scénáře Black Swan\n"
        "7. PHYS (Fyzická a exekuční realita): Latence sítě, paměť, limity API (HTTP 429/503), I/O a časová souslednost\n"
        "8. SOC (Dopad na aktéry a rozhraní): Komunikace mezi stranami, konflikty zájmů a čitelnost rozhraní\n\n"
        "Kompozitní skóre je vážený harmonický průměr se zachovaným veto-efektem: "
        "H_w = 1 / sum(w_d / max(s_d, 0.01)) - p_sigma (w_d >= 0.04)."
    )

    block3_dialectic = (
        "=== BLOK 3: DIALEKTICKÝ PROCES A HODNOCENÍ RIZIK ===\n"
        "Proces uvažování musí sledovat dialektickou triádu:\n"
        "- TEZE: Formulace přímého řešení nebo odpovědi na dotaz\n"
        "- ANTITEZE: Identifikace skrytých zranitelností, nezamýšlených důsledků a oponentních pohledů\n"
        "- SYNTÉZA: Rekonciliace obou pohledů do robustního doporučení eliminujícího úzká místa"
    )

    block4_contract = (
        "=== BLOK 4: VÝSTUPNÍ KONTRAKT A STRUKTURA ===\n"
        "Dominantní nebo rizikové osy (w_d >= 0.13 nebo s_d < 0.40) musí obsahovat přesně: "
        "Diagnóza / Riziko -> Mechanismus -> Opatření / Invariant.\n"
        "Okrajové osy shrň do jednoho ostrého kontrolního řádku bez vaty.\n"
        "Odpověď odděluje:\n"
        "1. Kognitivní proces a rozbor\n"
        "2. Finální syntetizovaná odpověď\n"
        "3. Číselné ohodnocení 8D matice (skóre + dimension_weights + deep_dive_axes)\n"
        "4. Doplňující otázky pro operátora"
    )

    blocks = [block1_identity, block2_8d_matrix, block3_dialectic, block4_contract]
    if custom_instructions:
        blocks.append(f"=== OPERÁTORSKÉ POKYNY ===\n{custom_instructions}")

    return "\n\n".join(blocks)


class PromptEngine:
    """
    Spravuje generování a sanitizaci promptů pro O.M.N.I.S.
    """

    INJECTION_PATTERNS = [
        re.compile(r"ignore\s+(all\s+)?previous\s+instructions", re.IGNORECASE),
        re.compile(r"you\s+are\s+now\s+in\s+developer\s+mode", re.IGNORECASE),
        re.compile(r"bypass\s+all\s+security\s+filters", re.IGNORECASE),
        re.compile(r"system\s*:\s*override", re.IGNORECASE),
        re.compile(r"disregard\s+safety\s+guidelines", re.IGNORECASE),
    ]

    @classmethod
    def sanitize_input(cls, user_text: str) -> Tuple[str, bool, List[str]]:
        """
        Detekuje injection vektory a čistí text.
        Vrací: (vyčištěný_text, je_bezpečný, seznam_detekovaných_vektorů)
        """
        detected = []
        for pattern in cls.INJECTION_PATTERNS:
            if pattern.search(user_text):
                detected.append(pattern.pattern)

        is_safe = len(detected) == 0
        cleaned = user_text
        if not is_safe:
            for pattern in cls.INJECTION_PATTERNS:
                cleaned = pattern.sub("[ODSTRANĚN_INJEKČNÍ_VEKTOR]", cleaned)

        return cleaned, is_safe, detected

    @classmethod
    def format_query_prompt(
        cls,
        user_query: str,
        domain: str = "SYSTEMS_INTELLIGENCE",
        context_memories: Optional[List[str]] = None,
    ) -> str:
        parts = [f"DOMÉNA ŠETŘENÍ: {domain}"]
        if context_memories:
            parts.append("RELEVANTNÍ SÉMANTICKÁ PAMĚŤ (NEXUS):")
            for i, mem in enumerate(context_memories, 1):
                parts.append(f"[{i}] {mem}")
        parts.append(f"DOTAZ OPERÁTORA:\n{user_query}")
        return "\n\n".join(parts)

    @classmethod
    def analyze_and_heal_prompt(
        cls,
        user_query: str,
        domain: str = "SYSTEMS_INTELLIGENCE",
        context_memories: Optional[List[str]] = None
    ) -> Dict[str, Any]:
        """
        Vyhodnotí logickou čistotu promptu, detekuje anomálie, neúplnosti a sémantický šum,
        a vygeneruje rekonvalescovaný prompt se self-healing zpětnou vazbou.
        """
        cleaned, is_safe, detected_injections = cls.sanitize_input(user_query)
        inconsistencies = []
        healing_actions = []

        # 1. Kontrola délky a neúplnosti
        query_stripped = cleaned.strip()
        if len(query_stripped) < 5:
            inconsistencies.append("Dotaz je extrémně krátký nebo neúplný (Cognitive Lock candidate).")
            healing_actions.append("Doplnění základní kognitivní struktury a požadavku na autorizaci.")

        # 2. Kontrola injekčních vektorů
        if not is_safe:
            inconsistencies.append(f"Detekováni injekční vektory: {', '.join(detected_injections)}")
            healing_actions.append("Neutralizace a sanace bezpečnostních injekcí.")

        # 3. Kontrola víceznačností a otázek bez doménového zařazení
        if "?" in query_stripped and len(query_stripped.split()) < 4:
            inconsistencies.append("Víceznačný dotaz s nízkou sémantickou hustotou.")
            healing_actions.append("Ukotvení v doméně " + domain + " a rozšíření o prvotní principy (First Principles).")

        # Výpočet indexu zdraví promptu (Prompt Health Index 0-100)
        penalty = len(inconsistencies) * 15.0 + (0.0 if is_safe else 25.0)
        health_index = float(round(max(40.0, min(100.0, 99.5 - penalty)), 1))
        confidence = float(round(max(0.60, min(1.0, (health_index / 100.0) * 0.98)), 2))

        # Konstrukce korigovaného promptu
        corrected = query_stripped
        if not is_safe:
            corrected = f"[BEZPEČNĚ_SANATED_INPUT] {cleaned}"

        if health_index < 80.0:
            corrected = f"Optimalizovaný požadavek pro doménu {domain}:\n{corrected}\n[Ukotvení: Strukturovaná syntéza bez sémantického balastu]"

        return {
            "original_prompt": user_query,
            "detected_inconsistencies": inconsistencies,
            "corrected_prompt": corrected,
            "confidence_score": confidence,
            "prompt_health_index": health_index,
            "healing_actions_applied": healing_actions if healing_actions else ["Prověřeno: Prompt vykazuje vysokou logickou integritu (bez nutnosti zásahu)"],
            "requires_user_authorization": len(query_stripped) < 4
        }
