"""
O.M.N.I.S. Sovereign Vault & Dynamic Remote Configuration Service
Centralizuje šifrované API/servisní klíče (PostgreSQL 17 `secret_vault`),
katalog modelů (`model_registry`), systémové prompty/persony/pravidla (`prompt_policies`)
a feature flagy / verze APK / kvóty / mapu endpointů (`runtime_config`).
"""

from __future__ import annotations

import logging
import os
import uuid
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional, Tuple

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from backend.app.llm_cascade import get_llm_cascade
from backend.config import _is_missing_or_placeholder, is_production_env
from backend.database import DatabaseUnavailableError, is_mock_session, set_pg_rls_context
from backend.gemini_service import CANONICAL_GEMINI_SLOTS, is_valid_gemini_key_format, key_pool
from backend.models import (
    AuditLog,
    ModelRegistryEntry,
    PromptPolicyEntry,
    RuntimeConfigEntry,
    SecretVaultEntry,
    User,
    UserProfile,
)
from backend.schemas.ssot import (
    BillingTier,
    ROTATION_NOTICE_SLOTS,
    VaultProvider,
    VaultSelectionMode,
    mask_tail_only,
    normalize_slot_alias,
    normalize_vault_provider,
)
from backend.security.gateway_guard import set_vault_sync_keys
from backend.security.in_memory_store import (
    fs_delete_doc,
    fs_get_doc,
    fs_list_collection,
    fs_set_doc,
)
from backend.security.vault_crypto import build_vault_aad, decrypt_secret, encrypt_secret, mask_secret

logger = logging.getLogger("omnis.vault_config")

ROLE_RANK = {
    "STANDARD_USER": 1,
    "AUDITOR": 2,
    "ADMIN_OPERATOR": 3,
}

# ==========================================================
# Default Seeds (migrated from client hardcoded definitions)
# ==========================================================

DEFAULT_RUNTIME_CONFIGS: List[Dict[str, Any]] = [
    {
        "key": "client_gate",
        "is_public_preauth": True,
        "description": "Minimální podporovaná verze APK a stav údržby dostupný před přihlášením.",
        "value_json": {
            "min_supported_version_code": 450,
            "recommended_version_code": 450,
            "maintenance_mode": False,
            "maintenance_message": "",
            "online_only": True,
            "intro_highlights": [
                {
                    "id": "8d_matrix",
                    "title": "8D Oktagon & Kokpit (AKGE-8D)",
                    "subtitle": "Harmonický průměr H_w, 28-párová provázanost a Kauzální Simulátor napříč 8 doménami.",
                },
                {
                    "id": "server_vault",
                    "title": "Zero-Secret Cloud Orchestrace",
                    "subtitle": "4 cloudové modely, klíče a politiky šifrované v PostgreSQL 17 Server Vaultu bez klíčů v APK.",
                },
                {
                    "id": "audit_forensics",
                    "title": "Kryptografická forenzika & Sync",
                    "subtitle": "Room v19 SQLCipher, ElectricSQL 1.8.1, pgvector 64D, Apache AGE a ZK auditní řetězec.",
                },
            ],
        },
    },
    {
        "key": "feature_flags",
        "is_public_preauth": False,
        "description": "Dynamické přepínače schopností O.M.N.I.S. mobilního klienta.",
        "value_json": {
            "multi_agent_enabled": True,
            "vision_ocr_enabled": True,
            "document_extract_enabled": True,
            "dialectic_debate_enabled": True,
            "comparison_synthesis_enabled": True,
            "voice_tts_enabled": True,
            "dev_diagnostics_enabled": True,
            "ai_lab_enabled": True,
            "server_vault_managed": True,
        },
    },
    {
        "key": "quotas",
        "is_public_preauth": False,
        "description": "Kvóty a limity tokenů/požadavků podle uživatelské role.",
        "value_json": {
            "STANDARD_USER": {
                "daily_requests": 120,
                "max_tokens_per_request": 4096,
                "max_concurrent_agents": 4,
                "allowed_tiers": ["eco", "standard"],
            },
            "AUDITOR": {
                "daily_requests": 500,
                "max_tokens_per_request": 8192,
                "max_concurrent_agents": 4,
                "allowed_tiers": ["eco", "standard", "pro"],
            },
            "ADMIN_OPERATOR": {
                "daily_requests": 5000,
                "max_tokens_per_request": 16384,
                "max_concurrent_agents": 8,
                "allowed_tiers": ["eco", "standard", "pro"],
            },
        },
    },
    {
        "key": "cascade_routing",
        "is_public_preauth": False,
        "description": "Parametry směrování kaskády LLM poskytovatelů, 3-klíčové sekvence a ECO optimalizace.",
        "value_json": {
            "mode": "all",
            "gemini_model": "gemini-3.5-flash-lite",
            "execution_model": "gemini-3.5-flash-lite",
            "key_rotation_mode": "AUTO",
            "pinned_key_slot": None,
            "allow_failover_on_manual": True,
            "timeout_ms": 15000,
            "eco_compression_ratio": 0.65,
            "max_failover_hops": 3,
        },
    },
    {
        "key": "endpoint_map",
        "is_public_preauth": False,
        "description": "Dynamická mapa relativních chráněných API endpointů pro mobilního klienta.",
        "value_json": {
            "bootstrap": "/api/v1/config/bootstrap",
            "preferences": "/api/v1/user/preferences",
            "omnis_process": "/api/v3/omnis/process",
            "cascade": "/api/v1/inference/cascade",
            "vision_ocr": "/api/v1/inference/vision-ocr",
            "document_extract": "/api/v1/inference/document-extract",
            "dialectic": "/api/v1/inference/dialectic",
            "compare": "/api/v1/inference/compare",
            "summarize": "/api/v1/inference/summarize",
            "sync_messages": "/api/v1/sync/messages",
            "admin_vault_keys": "/api/v1/admin/vault/keys",
            "admin_vault_sequence": "/api/v1/admin/vault/sequence",
            "admin_config_models": "/api/v1/admin/config/models",
            "admin_config_prompts": "/api/v1/admin/config/prompts",
            "admin_config_flags": "/api/v1/admin/config/flags",
            "admin_iam_users": "/api/admin/iam/users",
            "admin_iam_approvals": "/api/admin/iam/approvals",
        },
    },
]

DEFAULT_MODELS: List[Dict[str, Any]] = [
    {
        "model_id": "gemini-3.5-flash-lite",
        "provider": "gemini",
        "display_name": "Gemini 3.5 Flash-Lite (ECO)",
        "tier": "eco",
        "capabilities_json": ["text", "vision", "ocr", "document", "dialectic"],
        "allowed_roles_json": ["STANDARD_USER", "AUDITOR", "ADMIN_OPERATOR"],
        "priority": 10,
        "max_tokens": 8192,
        "is_enabled": True,
        "is_default_eco": True,
        "is_default_pro": False,
    },
    {
        "model_id": "gemini-3.8-flash",
        "provider": "gemini",
        "display_name": "Gemini 3.8 Flash (PRO — od 1.1.2027 $1.50/$7.50 za 1M)",
        "tier": "pro",
        "capabilities_json": ["text", "vision", "ocr", "document", "dialectic", "compare"],
        "allowed_roles_json": ["AUDITOR", "ADMIN_OPERATOR"],
        "priority": 20,
        "max_tokens": 16384,
        "is_enabled": True,
        "is_default_eco": False,
        "is_default_pro": True,
    },
    {
        "model_id": "llama-3.3-70b-versatile",
        "provider": "groq",
        "display_name": "Llama 3.3 70B Versatile (Groq)",
        "tier": "eco",
        "capabilities_json": ["text", "dialectic", "summarize"],
        "allowed_roles_json": ["STANDARD_USER", "AUDITOR", "ADMIN_OPERATOR"],
        "priority": 60,
        "max_tokens": 8192,
        "is_enabled": True,
        "is_default_eco": False,
        "is_default_pro": False,
    },
    {
        "model_id": "openrouter/free",
        "provider": "openrouter",
        "display_name": "OpenRouter Free Router",
        "tier": "eco",
        "capabilities_json": ["text", "dialectic", "summarize"],
        "allowed_roles_json": ["STANDARD_USER", "AUDITOR", "ADMIN_OPERATOR"],
        "priority": 70,
        "max_tokens": 4096,
        "is_enabled": True,
        "is_available": True,
        "availability_reason": None,
        "is_default_eco": False,
        "is_default_pro": False,
    },
]


DISALLOWED_LEGACY_MODEL_IDS = frozenset({
    "gemma4:e4b",
    "gemma4_local",
    "gemini-1.5-flash",
    "gemini-2.0-flash",
    "gemini-2.5-flash",
    "gemini-3.5-flash",
})


def _is_disallowed_model(model_id: str, provider: str, tier: str) -> bool:
    mid = str(model_id or "").strip().lower()
    prov = str(provider or "").strip().lower()
    t = str(tier or "").strip().lower()
    if mid in DISALLOWED_LEGACY_MODEL_IDS or mid.startswith("gemma4"):
        return True
    if t in ("edge", "local"):
        return True
    if "local" in prov or "ollama" in prov or "gemma4" in prov:
        return True
    return False


def get_canonical_models() -> List[Dict[str, Any]]:
    return [dict(m) for m in DEFAULT_MODELS]


def get_canonical_model_ids() -> set[str]:
    return {str(m["model_id"]) for m in DEFAULT_MODELS}

DEFAULT_PROMPT_POLICIES: List[Dict[str, Any]] = [
    {
        "policy_key": "standard_chat_prompt",
        "category": "system_prompt",
        "title": "Přirozená komunikační instrukce O.M.N.I.S. (STANDARD)",
        "min_role": "STANDARD_USER",
        "content_text": (
            "Jsi užitečný, věcný a přirozený AI partner. Odpovídej přímo na dotaz uživatele v jeho jazyce, "
            "jasně, srozumitelně a bez zbytečné omáčky. "
            "Nikdy do odpovědi nevypisuj interní názvy fází (Fáze I–V), 8D doménové matice, metriky SIGMA/OMEGA, "
            "kódy bran Gatekeeper G1–G6, ZK-PROOF ani komentáře o vlastním vnitřním uvažování."
        ),
        "config_json": {"mode": "STANDARD", "zero_fluff": True, "natural_chat": True},
    },
    {
        "policy_key": "master_system_prompt",
        "category": "system_prompt",
        "title": "Hlavní analytická instrukce O.M.N.I.S. (EXPERT — Ortogonální 8D)",
        "min_role": "STANDARD_USER",
        "content_text": (
            "Jsi odborný systémový analytik O.M.N.I.S. Zpracovávej vstupy věcně, přesně a s vysokou "
            "sémantickou hustotou bez umělé vaty. Vyhodnocuj dotaz přes 8 univerzálních ortogonálních os "
            "(SYS, ECON, PSYCH, ECO, LAW, SEC, PHYS, SOC). Pro každou dominantní nebo rizikovou osu "
            "dodrž striktně strukturu: Diagnóza / Riziko -> Mechanismus -> Opatření / Invariant. "
            "Okrajové osy s nízkou relevancí shrň jedním ostrým kontrolním řádkem a nikdy nevymýšlej "
            "nesouvisející přesahy. Interní názvy bran G1–G6, ZK-PROOF ani SIGMA/OMEGA nevypisuj do "
            "odpovědi uživateli, pokud si je výslovně nevyžádá."
        ),
        "config_json": {
            "phases": 5,
            "zero_fluff": True,
            "orthogonal_8d": True,
            "deep_dive_contract": ["Diagnóza", "Mechanismus", "Opatření"],
            "marginal_rule": "single_control_line",
            "w_min": 0.04,
            "deep_dive_weight_threshold": 0.13,
            "deep_dive_risk_threshold": 0.40,
        },
    },
    {
        "policy_key": "omnis_8d_orthogonal_v46",
        "category": "system_prompt",
        "title": "O.M.N.I.S. v4.6.0-GA — Ortogonální 8D politika & Dual-Gate G1–G6",
        "min_role": "STANDARD_USER",
        "content_text": (
            "Vyhodnoť vstup přes 8 ortogonálních os (SYS, ECON, PSYCH, ECO, LAW, SEC, PHYS, SOC). "
            "Každá aktivní osa v deep_dive_axes musí dodržet strukturu: "
            "[Diagnóza / Riziko] -> [Mechanismus] -> [Opatření / Invariant]. "
            "Okrajové osy odděl do jediného kontrolního řádku bez vaty. "
            "Ustanovení § 2161 odst. 5 OZ aplikuj výhradně v kontextu DomainContext.CONSUMER_LEGAL. "
            "Výpočetní invarianty: H_w = (1 / sum(w_d / max(min(s_d, 1.0), 0.01))) - p_red_team, "
            "w_min = 0.04, sigma < 0.85, S(8D) < 1.90 NOMINAL / < 2.08 WARNING / >= 2.08 BLOCKED, p_c = 0.38."
        ),
        "config_json": {
            "version": "4.6.0-GA",
            "axes": ["SYS", "ECON", "PSYCH", "ECO", "LAW", "SEC", "PHYS", "SOC"],
            "deep_dive_contract": [
                "[Diagnóza / Riziko]",
                "[Mechanismus]",
                "[Opatření / Invariant]",
            ],
            "marginal_rule": "single_control_line",
            "w_min": 0.04,
            "score_clamp": [0.01, 1.0],
            "deep_dive_weight_threshold": 0.13,
            "deep_dive_risk_threshold": 0.40,
            "sigma_max_exclusive": 0.85,
            "entropy_warning_nats": 1.90,
            "entropy_blocked_nats": 2.08,
            "percolation_threshold_pc": 0.38,
            "consumer_legal_isolation": "DomainContext.CONSUMER_LEGAL",
        },
    },
    {
        "policy_key": "vision_ocr_prompt",
        "category": "system_prompt",
        "title": "Vision OCR & Právní inspekce obrazu",
        "min_role": "STANDARD_USER",
        "content_text": (
            "Extrahuj přesně veškerý viditelný text, čísla, tabulky a vizuální struktury z obrázku. "
            "Identifikuj případná riziková ujednání nebo nesrovnalosti bez domýšlení."
        ),
        "config_json": {"preserve_layout": True, "extract_tables": True},
    },
    {
        "policy_key": "document_extract_prompt",
        "category": "system_prompt",
        "title": "Extrakce PDF a strukturovaných dokumentů",
        "min_role": "STANDARD_USER",
        "content_text": (
            "Převeď dokument na čistý strukturovaný text se zachováním nadpisů, odstavců a klíčových entit. "
            "Nevymýšlej neexistující pasáže."
        ),
        "config_json": {"max_chars": 24000},
    },
    {
        "policy_key": "dialectic_debate_prompt",
        "category": "system_prompt",
        "title": "Hluboká ortogonální 8D dialektická debata agentů",
        "min_role": "STANDARD_USER",
        "content_text": (
            "Vytvoř strukturovanou 8D dialektickou syntézu se 4 oponentními pohledy "
            "(Architekt, Skeptik, Regulátor, Inženýr) nad osami SYS, ECON, PSYCH, ECO, LAW, SEC, PHYS, SOC. "
            "Každý aktivní nález uveď ve formátu Diagnóza -> Mechanismus -> Opatření / Invariant a výsledek vrať jako JSON."
        ),
        "config_json": {
            "agents": ["architect", "skeptic", "regulator", "engineer"],
            "axes": ["SYS", "ECON", "PSYCH", "ECO", "LAW", "SEC", "PHYS", "SOC"],
            "deep_dive_contract": ["Diagnóza", "Mechanismus", "Opatření"],
        },
    },
    {
        "policy_key": "gatekeeper_thresholds",
        "category": "defense_rule",
        "title": "Prahové hodnoty brány Gatekeeper G1–G6",
        "min_role": "STANDARD_USER",
        "content_text": "Deterministická bezpečnostní pravidla ochrany proti injekci, toxicitě a halucinacím.",
        "config_json": {
            "block_entropy_threshold": 0.85,
            "red_team_min_score": 0.40,
            "require_explicit_refusal": True,
            "strict_prompt_sanitizer": True,
        },
    },
    {
        "policy_key": "legal_ocr_rules",
        "category": "defense_rule",
        "title": "Právní a OCR detekce smluvních rizik",
        "min_role": "STANDARD_USER",
        "content_text": "Detekce nevyvážených smluvních pokut, rozhodčích doložek a skrytých závazků.",
        "config_json": {
            "flag_keywords": ["smluvní pokuta", "rozhodčí doložka", "automatické prodloužení", "neomezená odpovědnost"],
            "eu_ai_act_audit": True,
        },
    },
    {
        "policy_key": "agent_SYS",
        "category": "persona",
        "title": "Osa SYS — Systémová topologie a vazby",
        "min_role": "STANDARD_USER",
        "content_text": (
            "Identifikuj úzká hrdla, Single Points of Failure (SPOF), stavové závislosti a zpětnovazební smyčky. "
            "Popiš, jak změna jednoho uzlu rozkmitá celek, ve formátu Diagnóza -> Mechanismus -> Opatření."
        ),
        "config_json": {
            "domain": "SYS",
            "display_name": "Systémová topologie a vazby",
            "default_weight": 0.125,
            "w_min": 0.04,
        },
    },
    {
        "policy_key": "agent_ECON",
        "category": "persona",
        "title": "Osa ECON — Ekonomika zdrojů a energie",
        "min_role": "STANDARD_USER",
        "content_text": (
            "Vyhodnoť poměr cena/výkon (tokeny, čas, výpočetní cykly, ROI, náklady obětované příležitosti a bod zvratu) "
            "ve formátu Diagnóza -> Mechanismus -> Opatření."
        ),
        "config_json": {
            "domain": "ECON",
            "display_name": "Ekonomika zdrojů a energie",
            "default_weight": 0.125,
            "w_min": 0.04,
        },
    },
    {
        "policy_key": "agent_PSYCH",
        "category": "persona",
        "title": "Osa PSYCH — Kognitivní a rozhodovací zátěž",
        "min_role": "STANDARD_USER",
        "content_text": (
            "Odhal tření pro člověka/operátora: kde udělá chybu, co přehlédne a kde hrozí únava z rozhodování "
            "či kognitivní zkreslení, ve formátu Diagnóza -> Mechanismus -> Opatření."
        ),
        "config_json": {
            "domain": "PSYCH",
            "display_name": "Kognitivní a rozhodovací zátěž",
            "default_weight": 0.125,
            "w_min": 0.04,
        },
    },
    {
        "policy_key": "agent_ECO",
        "category": "persona",
        "title": "Osa ECO — Udržitelnost a entropie systému",
        "min_role": "STANDARD_USER",
        "content_text": (
            "Posuď dlouhodobý technický a provozní dluh, rychlost degradace řešení v čase, křehkost a náročnost údržby "
            "ve formátu Diagnóza -> Mechanismus -> Opatření."
        ),
        "config_json": {
            "domain": "ECO",
            "display_name": "Udržitelnost a entropie systému",
            "default_weight": 0.125,
            "w_min": 0.04,
        },
    },
    {
        "policy_key": "agent_LAW",
        "category": "persona",
        "title": "Osa LAW — Pravidla, invarianty a limity",
        "min_role": "STANDARD_USER",
        "content_text": (
            "Hlídá nepřekročitelné hranice: zákony (GDPR, EU AI Act), SLA, smluvní závazky i tvrdá logická "
            "a byznysová pravidla s veto-efektem, ve formátu Diagnóza -> Mechanismus -> Invariant."
        ),
        "config_json": {
            "domain": "LAW",
            "display_name": "Pravidla, invarianty a limity",
            "default_weight": 0.125,
            "w_min": 0.04,
        },
    },
    {
        "policy_key": "agent_SEC",
        "category": "persona",
        "title": "Osa SEC — Adversariální odolnost a selhání",
        "min_role": "STANDARD_USER",
        "content_text": (
            "Analyzuj pohledem útočníka / Red Teamu: jak řešení rozbít, obejít, zneužít nebo zahltit v nejhorším "
            "scénáři (Black Swan), ve formátu Diagnóza -> Mechanismus -> Opatření."
        ),
        "config_json": {
            "domain": "SEC",
            "display_name": "Adversariální odolnost a selhání",
            "default_weight": 0.125,
            "w_min": 0.04,
        },
    },
    {
        "policy_key": "agent_PHYS",
        "category": "persona",
        "title": "Osa PHYS — Fyzická a exekuční realita",
        "min_role": "STANDARD_USER",
        "content_text": (
            "Ověř, kde teorie naráží na železo: latence sítě, paměť, limity API (HTTP 429/503), I/O a tvrdou "
            "časovou souslednost, ve formátu Diagnóza -> Mechanismus -> Opatření."
        ),
        "config_json": {
            "domain": "PHYS",
            "display_name": "Fyzická a exekuční realita",
            "default_weight": 0.125,
            "w_min": 0.04,
        },
    },
    {
        "policy_key": "agent_SOC",
        "category": "persona",
        "title": "Osa SOC — Dopad na aktéry a rozhraní",
        "min_role": "STANDARD_USER",
        "content_text": (
            "Vyhodnoť, jak se výsledek propíše do komunikace mezi stranami (zákazník, tým, úřad, externí API) "
            "a kde hrozí konflikt zájmů nebo nepochopení, ve formátu Diagnóza -> Mechanismus -> Opatření."
        ),
        "config_json": {
            "domain": "SOC",
            "display_name": "Dopad na aktéry a rozhraní",
            "default_weight": 0.125,
            "w_min": 0.04,
        },
    },
]

_DEFAULT_USER_PREFERENCES: Dict[str, Any] = {
    "language": "CS",
    "eco_mode": False,
    "preferred_model": "gemini-3.5-flash-lite",
    "experience_mode": "STANDARD",
    "priority_profile": "Balanced Core",
    "custom_domain_weights": {
        "SYS": 1.0, "ECON": 1.0, "PSYCH": 1.0, "ECO": 1.0,
        "LAW": 1.0, "SEC": 1.0, "PHYS": 1.0, "SOC": 1.0,
    },
    "saved_presets": [],
    "tts_enabled": False,
}

_ALLOWED_PREFERENCE_KEYS = set(_DEFAULT_USER_PREFERENCES.keys())


def _is_role_allowed(user_role: str, min_role: str) -> bool:
    return ROLE_RANK.get(user_role.upper(), 1) >= ROLE_RANK.get(min_role.upper(), 1)


def _now_iso() -> str:
    return datetime.now(timezone.utc).isoformat()


def _guard_mock_in_prod(operation: str) -> None:
    if is_production_env():
        raise DatabaseUnavailableError(f"Mock session zakázána v produkčním prostředí ({operation}).")


async def _commit_or_rollback(db: AsyncSession) -> None:
    try:
        await db.commit()
    except Exception:
        await db.rollback()
        raise


async def _record_admin_audit(
    db: AsyncSession,
    actor_email: str,
    action: str,
    target: str,
    details: Dict[str, Any],
) -> None:
    if is_mock_session(db):
        _guard_mock_in_prod("record_admin_audit")
        fs_set_doc(
            "audit_logs",
            str(uuid.uuid4()),
            {
                "actor_email": actor_email,
                "target_email": target,
                "action": action,
                "details": details,
                "created_at": _now_iso(),
            },
            merge=False,
        )
        return
    db.add(
        AuditLog(
            actor_email=actor_email,
            target_email=target,
            action=action,
            details=details,
        )
    )


def _discover_env_vault_seeds() -> List[Tuple[str, str, str, int]]:
    """Vrací (slot_name, provider, raw_value, priority) pro počáteční import env klíčů do trezoru."""
    seeds: List[Tuple[str, str, str, int]] = []
    seen = set()

    env_candidates = [
        ("GEMINI_PRIMARY", "gemini", ["GEMINI_API_KEY", "GEMINI_API_KEY1", "GEMINI_API_KEY_1"], 10),
        ("GEMINI_BACKUP_2", "gemini", ["GEMINI_API_KEY2", "GEMINI_API_KEY_2"], 20),
        ("GEMINI_BACKUP_3", "gemini", ["GEMINI_API_KEY3", "GEMINI_API_KEY_3"], 30),
        ("GROQ_PRIMARY", "groq", ["GROQ_API_KEY"], 40),
        ("OPENROUTER_PRIMARY", "openrouter", ["OPENROUTER_API_KEY"], 50),
        ("OMNIS_SYNC_PRIMARY", "sync", ["OMNIS_SYNC_API_KEY", "OMNIS_GATEWAY_TOKEN"], 60),
    ]
    for slot_name, provider, keys, prio in env_candidates:
        val = ""
        for k in keys:
            cand = os.getenv(k, "").strip()
            if cand and not _is_missing_or_placeholder(cand):
                val = cand
                break
        if val and val not in seen:
            seen.add(val)
            seeds.append((slot_name, provider, val, prio))
    return seeds


async def seed_defaults_and_reload_vault(db: AsyncSession) -> None:
    """
    Idempotentně inicializuje výchozí tabulky `runtime_config`, `model_registry`,
    `prompt_policies` a importuje počáteční env klíče do `secret_vault`,
    poté za běhu přenačte serverové fondy klíčů a LLM kaskádu.
    """
    if is_mock_session(db):
        _guard_mock_in_prod("seed_defaults_and_reload_vault")
        for cfg in DEFAULT_RUNTIME_CONFIGS:
            if not fs_get_doc("runtime_config", cfg["key"]):
                fs_set_doc("runtime_config", cfg["key"], {**cfg, "version": 1, "updated_at": _now_iso()}, merge=False)
        for existing_m in list(fs_list_collection("model_registry")):
            em_id = str(existing_m.get("model_id", ""))
            if _is_disallowed_model(em_id, str(existing_m.get("provider", "")), str(existing_m.get("tier", ""))):
                existing_m["is_enabled"] = False
                existing_m["is_available"] = False
                existing_m["is_default_eco"] = False
                existing_m["is_default_pro"] = False
                existing_m["availability_reason"] = "removed_local_or_deprecated"
                fs_set_doc("model_registry", em_id, existing_m, merge=False)
        for m in DEFAULT_MODELS:
            if not fs_get_doc("model_registry", m["model_id"]):
                fs_set_doc("model_registry", m["model_id"], {**m, "updated_at": _now_iso()}, merge=False)
        for p in DEFAULT_PROMPT_POLICIES:
            if not fs_get_doc("prompt_policies", p["policy_key"]):
                fs_set_doc("prompt_policies", p["policy_key"], {**p, "version": 1, "is_active": True, "updated_at": _now_iso()}, merge=False)

        for slot_name, provider, raw_val, prio in _discover_env_vault_seeds():
            if not fs_get_doc("secret_vault", slot_name):
                entry_id = str(uuid.uuid4())
                aad = build_vault_aad(provider=provider, entry_id=entry_id)
                fs_set_doc(
                    "secret_vault",
                    slot_name,
                    {
                        "id": entry_id,
                        "slot_name": slot_name,
                        "provider": provider,
                        "encrypted_value": encrypt_secret(raw_val, aad=aad),
                        "masked_preview": mask_secret(raw_val),
                        "is_active": True,
                        "priority": prio,
                        "status": "ACTIVE",
                        "fail_count": 0,
                        "success_count": 0,
                        "last_error": None,
                        "rotated_by": "system_bootstrap",
                        "created_at": _now_iso(),
                        "updated_at": _now_iso(),
                    },
                    merge=False,
                )
        await reload_runtime_key_pools(db)
        return

    # PostgreSQL / SQLite
    for cfg in DEFAULT_RUNTIME_CONFIGS:
        existing = await db.get(RuntimeConfigEntry, cfg["key"])
        if not existing:
            db.add(
                RuntimeConfigEntry(
                    key=cfg["key"],
                    value_json=cfg["value_json"],
                    description=cfg["description"],
                    is_public_preauth=cfg["is_public_preauth"],
                    updated_by="system_bootstrap",
                    version=1,
                )
            )

    existing_models_res = await db.execute(select(ModelRegistryEntry))
    for existing_row in existing_models_res.scalars().all():
        if _is_disallowed_model(existing_row.model_id, existing_row.provider, existing_row.tier):
            existing_row.is_enabled = False
            existing_row.is_available = False
            existing_row.is_default_eco = False
            existing_row.is_default_pro = False
            existing_row.availability_reason = "removed_local_or_deprecated"

    for m in DEFAULT_MODELS:
        existing = await db.get(ModelRegistryEntry, m["model_id"])
        if not existing:
            db.add(ModelRegistryEntry(**m))

    for p in DEFAULT_PROMPT_POLICIES:
        existing = await db.get(PromptPolicyEntry, p["policy_key"])
        if not existing:
            db.add(PromptPolicyEntry(**p, is_active=True, version=1, updated_by="system_bootstrap"))

    for slot_name, provider, raw_val, prio in _discover_env_vault_seeds():
        res = await db.execute(select(SecretVaultEntry).where(SecretVaultEntry.slot_name == slot_name))
        if not res.scalar_one_or_none():
            entry_id = str(uuid.uuid4())
            aad = build_vault_aad(provider=provider, entry_id=entry_id)
            db.add(
                SecretVaultEntry(
                    id=entry_id,
                    slot_name=slot_name,
                    provider=provider,
                    encrypted_value=encrypt_secret(raw_val, aad=aad),
                    masked_preview=mask_secret(raw_val),
                    is_active=True,
                    priority=prio,
                    status="ACTIVE",
                    rotated_by="system_bootstrap",
                )
            )

    await _commit_or_rollback(db)
    await reload_runtime_key_pools(db)


async def _load_all_vault_rows(db: AsyncSession) -> List[Dict[str, Any]]:
    if is_mock_session(db):
        _guard_mock_in_prod("load_all_vault_rows")
        rows = fs_list_collection("secret_vault")
        rows.sort(key=lambda r: (int(r.get("priority", 100)), str(r.get("slot_name", ""))))
        return rows

    res = await db.execute(
        select(SecretVaultEntry).order_by(SecretVaultEntry.priority.asc(), SecretVaultEntry.slot_name.asc())
    )
    return [
        {
            "id": e.id,
            "slot_name": e.slot_name,
            "provider": e.provider,
            "encrypted_value": e.encrypted_value,
            "masked_preview": e.masked_preview,
            "endpoint_url": getattr(e, "endpoint_url", None),
            "is_active": e.is_active,
            "priority": e.priority,
            "status": e.status,
            "fail_count": e.fail_count,
            "success_count": e.success_count,
            "last_http_status": getattr(e, "last_http_status", None),
            "last_error": e.last_error,
            "rotated_by": e.rotated_by,
            "last_tested_at": e.last_tested_at.isoformat() if e.last_tested_at else None,
            "updated_at": e.updated_at.isoformat() if e.updated_at else None,
        }
        for e in res.scalars().all()
    ]


async def _load_runtime_config_map(db: AsyncSession) -> Dict[str, Dict[str, Any]]:
    if is_mock_session(db):
        _guard_mock_in_prod("load_runtime_config_map")
        items = fs_list_collection("runtime_config")
        if not items:
            return {c["key"]: {**c, "version": 1} for c in DEFAULT_RUNTIME_CONFIGS}
        return {str(c["key"]): c for c in items}

    res = await db.execute(select(RuntimeConfigEntry))
    rows = res.scalars().all()
    if not rows:
        return {c["key"]: {**c, "version": 1} for c in DEFAULT_RUNTIME_CONFIGS}
    return {
        r.key: {
            "key": r.key,
            "value_json": r.value_json or {},
            "description": r.description,
            "is_public_preauth": bool(r.is_public_preauth),
            "version": int(r.version or 1),
            "updated_by": r.updated_by,
        }
        for r in rows
    }


async def reload_runtime_key_pools(db: AsyncSession) -> None:
    """Dešifruje aktivní klíče v paměti a přepne `GeminiKeyPool`, `LLMCascadeRouter` a `gateway_guard`."""
    rows = await _load_all_vault_rows(db)
    gemini_entries: List[Tuple[str, str]] = []
    first_gemini = ""
    first_groq = ""
    first_openrouter = ""
    sync_keys: List[str] = []

    for r in rows:
        if not r.get("is_active", True):
            continue
        try:
            row_id = str(r.get("id", ""))
            row_provider = str(r.get("provider", "")).lower()
            aad = build_vault_aad(provider=row_provider, entry_id=row_id)
            raw_val = decrypt_secret(str(r.get("encrypted_value", "")), aad=aad)
        except Exception as exc:
            logger.warning("Nelze dešifrovat trezorový klíč %s: %s", r.get("slot_name"), exc)
            continue
        if not raw_val:
            continue
        provider = str(r.get("provider", "")).lower()
        slot_name = str(r.get("slot_name", "SLOT"))
        if provider == "gemini":
            gemini_entries.append((slot_name, raw_val))
            if not first_gemini:
                first_gemini = raw_val
        elif provider == "groq" and not first_groq:
            first_groq = raw_val
        elif provider == "openrouter" and not first_openrouter:
            first_openrouter = raw_val
        elif provider == "sync":
            sync_keys.append(raw_val)

    cfg_map = await _load_runtime_config_map(db)
    cascade_cfg = (cfg_map.get("cascade_routing") or {}).get("value_json") or {}
    key_rotation_mode = str(cascade_cfg.get("key_rotation_mode") or "AUTO").strip().upper()
    pinned_key_slot = cascade_cfg.get("pinned_key_slot")
    if pinned_key_slot:
        pinned_key_slot = str(pinned_key_slot).strip().upper()
    allow_failover_on_manual = bool(cascade_cfg.get("allow_failover_on_manual", True))

    # Aktualizace key_pool (pokud jsou v trezoru záznamy, použijí se prioritně; pokud je prázdný a nejsou žádné vault záznamy, ponechá se env bootstrap)
    if gemini_entries or rows:
        key_pool.reload_from_vault(
            gemini_entries,
            key_mode=key_rotation_mode,
            pinned_slot=pinned_key_slot,
            allow_failover=allow_failover_on_manual,
        )

    active_entry = key_pool.get_active_entry()
    active_slot_name = active_entry.name if active_entry else (gemini_entries[0][0] if gemini_entries else None)
    effective_gemini_entries = (
        gemini_entries
        if (gemini_entries or rows)
        else [(e.name, e.raw_key) for e in key_pool.entries]
    )

    cascade_router = get_llm_cascade()
    cascade_router.reload_from_vault(
        {
            "gemini_entries": effective_gemini_entries,
            "gemini_key": first_gemini if (first_gemini or rows) else cascade_router.gemini_key,
            "groq_key": first_groq if (first_groq or rows) else cascade_router.groq_key,
            "openrouter_key": first_openrouter if (first_openrouter or rows) else cascade_router.openrouter_key,
            "mode": cascade_cfg.get("mode") or cascade_router.mode,
            "gemini_model": cascade_cfg.get("gemini_model") or cascade_router.gemini_model,
            "execution_model": cascade_cfg.get("execution_model") or cascade_cfg.get("gemini_model") or cascade_router.execution_model,
            "key_rotation_mode": key_pool.key_mode,
            "pinned_key_slot": key_pool.pinned_slot,
            "active_key_slot": active_slot_name,
            "allow_failover_on_manual": key_pool.allow_failover_on_manual,
            "reset_breakers": True,
        }
    )
    set_vault_sync_keys(sync_keys)


async def get_active_prompt_policy(policy_key: str, db: Optional[AsyncSession] = None) -> Dict[str, Any]:
    """Načte aktivní prompt nebo bezpečnostní politiku ze serverového trezoru (s bezpečným výchozím zálohováním)."""
    if db is not None:
        if is_mock_session(db):
            _guard_mock_in_prod("get_active_prompt_policy")
            doc = fs_get_doc("prompt_policies", policy_key)
            if doc and doc.get("is_active", True):
                return doc
        else:
            row = await db.get(PromptPolicyEntry, policy_key)
            if row and row.is_active:
                return {
                    "policy_key": row.policy_key,
                    "category": row.category,
                    "title": row.title,
                    "content_text": row.content_text,
                    "config_json": row.config_json or {},
                    "version": row.version,
                    "min_role": row.min_role,
                }
    for default_p in DEFAULT_PROMPT_POLICIES:
        if default_p["policy_key"] == policy_key:
            return default_p
    return {"policy_key": policy_key, "content_text": "", "config_json": {}, "version": 1}


async def build_client_gate_payload(db: AsyncSession) -> Dict[str, Any]:
    """Veřejný pre-auth endpoint — vrací pouze minimální verzi APK, stav údržby a krátký úvod."""
    cfg_map = await _load_runtime_config_map(db)
    gate = (cfg_map.get("client_gate") or {}).get("value_json") or {}
    return {
        "status": "ok",
        "min_supported_version_code": int(gate.get("min_supported_version_code", 450)),
        "recommended_version_code": int(gate.get("recommended_version_code", 450)),
        "maintenance_mode": bool(gate.get("maintenance_mode", False)),
        "maintenance_message": str(gate.get("maintenance_message", "")),
        "online_only": True,
        "intro_highlights": gate.get("intro_highlights") or DEFAULT_RUNTIME_CONFIGS[0]["value_json"]["intro_highlights"],
        "server_time": _now_iso(),
    }


async def _load_user_preferences(user: User, db: AsyncSession) -> Dict[str, Any]:
    merged = dict(_DEFAULT_USER_PREFERENCES)
    if is_mock_session(db):
        _guard_mock_in_prod("load_user_preferences")
        profile = fs_get_doc("user_profiles", str(user.id)) or {}
        prefs = profile.get("preferences_json") or {}
    else:
        await set_pg_rls_context(db, str(user.id), str(user.role or "STANDARD_USER"))
        res = await db.execute(select(UserProfile).where(UserProfile.user_id == str(user.id)))
        profile = res.scalar_one_or_none()
        prefs = (profile.preferences_json or {}) if profile else {}
    if isinstance(prefs, dict):
        merged.update(prefs)
    return merged


async def update_user_preferences(
    user: User,
    patch: Dict[str, Any],
    db: AsyncSession,
) -> Dict[str, Any]:
    clean_patch = {k: v for k, v in patch.items() if k in _ALLOWED_PREFERENCE_KEYS and v is not None}
    current = await _load_user_preferences(user, db)
    current.update(clean_patch)

    if is_mock_session(db):
        _guard_mock_in_prod("update_user_preferences")
        profile = fs_get_doc("user_profiles", str(user.id)) or {
            "id": str(uuid.uuid4()),
            "user_id": str(user.id),
            "preferences_json": {},
        }
        profile["preferences_json"] = current
        fs_set_doc("user_profiles", str(user.id), profile, merge=True)
        return current

    await set_pg_rls_context(db, str(user.id), str(user.role or "STANDARD_USER"))
    res = await db.execute(select(UserProfile).where(UserProfile.user_id == str(user.id)))
    profile = res.scalar_one_or_none()
    if not profile:
        profile = UserProfile(user_id=str(user.id), preferences_json=current)
        db.add(profile)
    else:
        profile.preferences_json = current
    await _commit_or_rollback(db)
    return current


def _sanitize_vault_entry_public(entry: Dict[str, Any]) -> Dict[str, Any]:
    """Vrací striktně maskovaný popis klíče (pouze koncové 4 znaky) — NIKDY plaintext ani prefixy."""
    slot_norm = normalize_slot_alias(str(entry.get("slot_name") or ""))
    return {
        "id": entry.get("id"),
        "slot_name": slot_norm,
        "provider": entry.get("provider"),
        "masked_preview": mask_tail_only(str(entry.get("masked_preview") or "")),
        "endpoint_url": entry.get("endpoint_url"),
        "is_active": bool(entry.get("is_active", True)),
        "priority": int(entry.get("priority", 100)),
        "status": entry.get("status", "ACTIVE"),
        "fail_count": int(entry.get("fail_count", 0)),
        "success_count": int(entry.get("success_count", 0)),
        "last_http_status": entry.get("last_http_status"),
        "last_error": entry.get("last_error"),
        "rotated_by": entry.get("rotated_by"),
        "last_tested_at": entry.get("last_tested_at"),
        "updated_at": entry.get("updated_at"),
        "rotation_notice_required": slot_norm in ROTATION_NOTICE_SLOTS,
    }


async def build_bootstrap_payload(user: User, db: AsyncSession) -> Dict[str, Any]:
    """
    Post-login dynamická konfigurace pro mobilního klienta filtrovaná podle role uživatele.
    Nikdy nevydává surové API/servisní klíče.
    """
    user_role = str(user.role or "STANDARD_USER").upper()
    cfg_map = await _load_runtime_config_map(db)

    if is_mock_session(db):
        _guard_mock_in_prod("build_bootstrap_payload")
        raw_models = fs_list_collection("model_registry") or list(DEFAULT_MODELS)
        raw_policies = fs_list_collection("prompt_policies") or list(DEFAULT_PROMPT_POLICIES)
    else:
        await set_pg_rls_context(db, str(user.id), user_role)
        m_res = await db.execute(select(ModelRegistryEntry).order_by(ModelRegistryEntry.priority.asc()))
        raw_models = [
            {
                "model_id": m.model_id,
                "provider": m.provider,
                "display_name": m.display_name,
                "tier": m.tier,
                "capabilities": m.capabilities_json or [],
                "allowed_roles": m.allowed_roles_json or ["STANDARD_USER", "AUDITOR", "ADMIN_OPERATOR"],
                "priority": m.priority,
                "max_tokens": m.max_tokens,
                "is_enabled": m.is_enabled,
                "is_available": bool(getattr(m, "is_available", True)),
                "availability_reason": getattr(m, "availability_reason", None),
                "last_verified_at": m.last_verified_at.isoformat() if getattr(m, "last_verified_at", None) else None,
                "is_default_eco": m.is_default_eco,
                "is_default_pro": m.is_default_pro,
            }
            for m in m_res.scalars().all()
        ] or [
            {
                **{k: v for k, v in dm.items() if k not in ("capabilities_json", "allowed_roles_json")},
                "capabilities": dm["capabilities_json"],
                "allowed_roles": dm["allowed_roles_json"],
                "is_available": dm.get("is_available", True),
                "availability_reason": dm.get("availability_reason"),
            }
            for dm in DEFAULT_MODELS
        ]

        p_res = await db.execute(select(PromptPolicyEntry))
        raw_policies = [
            {
                "policy_key": p.policy_key,
                "category": p.category,
                "title": p.title,
                "content_text": p.content_text,
                "config_json": p.config_json or {},
                "version": p.version,
                "is_active": p.is_active,
                "min_role": p.min_role,
            }
            for p in p_res.scalars().all()
        ] or list(DEFAULT_PROMPT_POLICIES)

    # Role filtering for models
    allowed_models: List[Dict[str, Any]] = []
    for m in raw_models:
        caps = m.get("capabilities") if "capabilities" in m else m.get("capabilities_json", [])
        roles = m.get("allowed_roles") if "allowed_roles" in m else m.get("allowed_roles_json", [])
        if not m.get("is_enabled", True):
            continue
        if _is_disallowed_model(str(m.get("model_id", "")), str(m.get("provider", "")), str(m.get("tier", ""))):
            continue
        if user_role == "ADMIN_OPERATOR" or not roles or user_role in roles:
            allowed_models.append(
                {
                    "model_id": m["model_id"],
                    "provider": m["provider"],
                    "display_name": m["display_name"],
                    "tier": m["tier"],
                    "capabilities": caps,
                    "priority": int(m.get("priority", 100)),
                    "max_tokens": int(m.get("max_tokens", 4096)),
                    "is_available": bool(m.get("is_available", True)),
                    "availability_reason": m.get("availability_reason"),
                    "last_verified_at": m.get("last_verified_at"),
                    "is_default_eco": bool(m.get("is_default_eco", False)),
                    "is_default_pro": bool(m.get("is_default_pro", False)),
                }
            )
    allowed_models.sort(key=lambda x: x["priority"])

    # Personas & defense metadata (no secret internals leaked)
    personas: List[Dict[str, Any]] = []
    defense_rules: Dict[str, Any] = {}
    for p in raw_policies:
        if not p.get("is_active", True):
            continue
        if not _is_role_allowed(user_role, str(p.get("min_role", "STANDARD_USER"))):
            continue
        cat = str(p.get("category", ""))
        if cat == "persona":
            cfg = p.get("config_json") or {}
            personas.append(
                {
                    "policy_key": p["policy_key"],
                    "domain": cfg.get("domain") or p["policy_key"].replace("agent_", ""),
                    "title": p.get("title"),
                    "display_name": cfg.get("display_name") or p.get("title"),
                    "default_weight": float(cfg.get("default_weight", 1.0)),
                }
            )
        elif cat == "defense_rule":
            defense_rules[p["policy_key"]] = p.get("config_json") or {}

    quotas_map = (cfg_map.get("quotas") or {}).get("value_json") or DEFAULT_RUNTIME_CONFIGS[2]["value_json"]
    role_quota = quotas_map.get(user_role) or quotas_map.get("STANDARD_USER") or {}
    feature_flags = (cfg_map.get("feature_flags") or {}).get("value_json") or DEFAULT_RUNTIME_CONFIGS[1]["value_json"]
    endpoint_map = (cfg_map.get("endpoint_map") or {}).get("value_json") or DEFAULT_RUNTIME_CONFIGS[4]["value_json"]
    cascade_routing = (cfg_map.get("cascade_routing") or {}).get("value_json") or DEFAULT_RUNTIME_CONFIGS[3]["value_json"]
    client_gate = (cfg_map.get("client_gate") or {}).get("value_json") or DEFAULT_RUNTIME_CONFIGS[0]["value_json"]

    config_version = sum(int(v.get("version", 1)) for v in cfg_map.values())
    user_prefs = await _load_user_preferences(user, db)

    payload: Dict[str, Any] = {
        "config_version": config_version,
        "server_time": _now_iso(),
        "user": {
            "id": str(user.id),
            "username": user.username,
            "email": user.email,
            "role": user_role,
        },
        "client_gate": {
            "min_supported_version_code": int(client_gate.get("min_supported_version_code", 450)),
            "recommended_version_code": int(client_gate.get("recommended_version_code", 450)),
            "maintenance_mode": bool(client_gate.get("maintenance_mode", False)),
            "maintenance_message": str(client_gate.get("maintenance_message", "")),
        },
        "feature_flags": feature_flags,
        "quotas": role_quota,
        "cascade_routing": {
            "mode": cascade_routing.get("mode", "all"),
            "timeout_ms": int(cascade_routing.get("timeout_ms", 15000)),
            "eco_compression_ratio": float(cascade_routing.get("eco_compression_ratio", 0.65)),
        },
        "endpoint_map": endpoint_map,
        "models": allowed_models,
        "personas": personas,
        "defense_rules": defense_rules,
        "preferences": user_prefs,
        "zero_secret_client": True,
    }

    if user_role == "ADMIN_OPERATOR":
        vault_rows = await _load_all_vault_rows(db)
        payload["admin_vault_summary"] = [_sanitize_vault_entry_public(r) for r in vault_rows]
        payload["admin_execution_config"] = await get_admin_execution_config(db)
        payload["vault_snapshot"] = await build_vault_snapshot(db, user=user)

    return payload


def build_billing_snapshot(
    *,
    prompt_tokens: int = 0,
    completion_tokens: int = 0,
    billing_tier: str = BillingTier.FREE_TIER.value,
) -> Dict[str, Any]:
    """Vrací jednotný finanční a FX výkaz s rozlišením odhadované hodnoty tokenů a skutečně účtované částky."""
    try:
        fx_rate = max(1.0, float(os.getenv("OMNIS_FX_USD_CZK", "23.50")))
    except ValueError:
        fx_rate = 23.50
    fx_source = os.getenv("OMNIS_FX_SOURCE", "ČNB / referenční střed")
    fx_updated = os.getenv("OMNIS_FX_UPDATED_AT", datetime.now(timezone.utc).strftime("%Y-%m-%dT00:00:00Z"))

    # Konzervativní horní sazba pro gemini-3.8-flash od 1.1.2027 ($1.50 / $7.50 za 1M; cached $0.15)
    est_usd = round((max(0, prompt_tokens) * 0.00000010) + (max(0, completion_tokens) * 0.00000040), 6)
    est_czk = round(est_usd * fx_rate, 4)
    is_paid = str(billing_tier).upper() == BillingTier.PAID_TIER.value
    actual_usd = est_usd if is_paid else 0.0
    actual_czk = round(actual_usd * fx_rate, 4)

    eco_baseline_usd = round((max(0, prompt_tokens) * 0.00000150) + (max(0, completion_tokens) * 0.00000750), 6)
    eco_savings_usd = round(max(0.0, eco_baseline_usd - est_usd), 6)
    eco_savings_czk = round(eco_savings_usd * fx_rate, 4)

    return {
        "billing_tier": BillingTier.PAID_TIER.value if is_paid else BillingTier.FREE_TIER.value,
        "estimated_token_value_usd": est_usd,
        "estimated_token_value_czk": est_czk,
        "actual_billed_usd": actual_usd,
        "actual_billed_czk": actual_czk,
        "eco_baseline_model": "gemini-3.8-flash",
        "eco_baseline_usd": eco_baseline_usd,
        "eco_savings_usd": eco_savings_usd,
        "eco_savings_czk": eco_savings_czk,
        "fx_usd_czk_rate": fx_rate,
        "fx_source": fx_source,
        "fx_updated_at": fx_updated,
    }


async def build_vault_snapshot(db: AsyncSession, user: Optional[User] = None) -> Dict[str, Any]:
    """Jediný zdroj pravdy (SSOT) pro počet klíčů, aktivní model, režim výběru a varování rotace."""
    rows = await _load_all_vault_rows(db)
    exec_cfg = await get_admin_execution_config(db)
    total_cnt = len(rows)
    active_cnt = sum(1 for r in rows if bool(r.get("is_active", True)))
    paused_cnt = max(0, total_cnt - active_cnt)

    notice_slots = sorted(
        {
            normalize_slot_alias(str(r.get("slot_name") or ""))
            for r in rows
            if normalize_slot_alias(str(r.get("slot_name") or "")) in ROTATION_NOTICE_SLOTS
        }
    )

    from backend.security.rate_limit_guard import rate_limiter

    quota = rate_limiter.local_quota_snapshot(user) if user is not None else {
        "requests_used": 0,
        "requests_limit": 5000,
        "tokens_used": 0,
        "tokens_limit": 1000000,
        "persistence_mode": "IN_MEMORY_SINGLE_WORKER",
        "resets_on_restart": True,
    }
    raw_mode = str(exec_cfg.get("key_rotation_mode") or "AUTO").upper()
    selection_mode = (
        VaultSelectionMode.MANUAL_OVERRIDE.value
        if raw_mode == "MANUAL"
        else VaultSelectionMode.AUTO_ROTATION.value
    )
    billing_tier = os.getenv("OMNIS_BILLING_TIER", BillingTier.FREE_TIER.value)
    billing = build_billing_snapshot(
        prompt_tokens=int(quota.get("tokens_used", 0) or 0),
        completion_tokens=0,
        billing_tier=billing_tier,
    )

    return {
        "active_admin_model_id": exec_cfg["execution_model"],
        "selection_mode": selection_mode,
        "key_rotation_mode": raw_mode,
        "total_key_count": total_cnt,
        "active_key_count": active_cnt,
        "paused_key_count": paused_cnt,
        "rotation_notice_required": len(notice_slots) > 0,
        "rotation_notice_slots": notice_slots,
        "billing": billing,
    }


async def get_admin_execution_config(db: AsyncSession) -> Dict[str, Any]:
    """Vrací aktuální exekuční konfiguraci administrátora (model + 3-klíčová sekvence bez plaintext klíčů)."""
    cfg_map = await _load_runtime_config_map(db)
    cascade_cfg = (cfg_map.get("cascade_routing") or {}).get("value_json") or {}
    seq_state = key_pool.get_sequence_state()
    execution_model = str(
        cascade_cfg.get("execution_model")
        or cascade_cfg.get("gemini_model")
        or get_llm_cascade().execution_model
        or "gemini-3.5-flash-lite"
    )
    return {
        "execution_model": execution_model,
        "active_admin_model_id": execution_model,
        "cascade_mode": str(cascade_cfg.get("mode") or get_llm_cascade().mode or "all"),
        "key_rotation_mode": str(seq_state.get("mode") or cascade_cfg.get("key_rotation_mode") or "AUTO"),
        "pinned_key_slot": seq_state.get("pinned_slot") or cascade_cfg.get("pinned_key_slot"),
        "active_key_slot": seq_state.get("active_slot"),
        "allow_failover_on_manual": bool(
            seq_state.get("allow_failover_on_manual", cascade_cfg.get("allow_failover_on_manual", True))
        ),
        "canonical_slots": list(CANONICAL_GEMINI_SLOTS),
        "pool_runtime": seq_state.get("slots", []),
    }


async def resolve_execution_preferences(
    *,
    user: User,
    requested_model: Optional[str],
    requested_key_slot: Optional[str],
    db: AsyncSession,
) -> Tuple[Optional[str], Optional[str]]:
    """
    Určí výsledný model a slot klíče pro inferenci dle role uživatele a aktivní konfigurace:
    - Non-admin: `key_slot` je zakázán (HTTP 403), model = explicitní požadavek nebo user preference.
    - ADMIN_OPERATOR: může použít explicitní model/key_slot z požadavku, jinak serverový admin_execution_config.
    """
    from backend.security.rate_limit_guard import authorize_admin_key_slot, validate_model_against_registry

    clean_slot = authorize_admin_key_slot(requested_key_slot, user)
    validated_model = await validate_model_against_registry(
        requested_model,
        str(user.role or "STANDARD_USER"),
        db,
    )
    role_upper = str(user.role or "STANDARD_USER").upper()
    prefs = await _load_user_preferences(user, db)
    pref_model = str(prefs.get("preferred_model") or "").strip() or None

    if role_upper != "ADMIN_OPERATOR":
        return validated_model or pref_model, None

    cfg_map = await _load_runtime_config_map(db)
    cascade_cfg = (cfg_map.get("cascade_routing") or {}).get("value_json") or {}
    admin_exec_model = str(cascade_cfg.get("execution_model") or "").strip() or None
    effective_model = validated_model or admin_exec_model or pref_model

    seq_mode = str(key_pool.key_mode or cascade_cfg.get("key_rotation_mode") or "AUTO").upper()
    pinned = key_pool.pinned_slot or cascade_cfg.get("pinned_key_slot")
    effective_slot = clean_slot or (str(pinned).strip().upper() if (seq_mode == "MANUAL" and pinned) else None)
    return effective_model, effective_slot


# ==========================================================
# Admin Operations (Vault Keys, Models, Prompts, Flags)
# ==========================================================

async def list_vault_keys_masked(db: AsyncSession) -> List[Dict[str, Any]]:
    rows = await _load_all_vault_rows(db)
    return [_sanitize_vault_entry_public(r) for r in rows]


def _validate_optional_endpoint_url(endpoint_url: Optional[str], clean_provider: str) -> Optional[str]:
    if endpoint_url is None:
        return None
    cleaned = str(endpoint_url).strip()
    if not cleaned:
        return None
    if not cleaned.startswith("https://"):
        raise ValueError("Endpoint URL musí používat HTTPS (https://).")
    return cleaned.rstrip("/")


async def upsert_vault_key(
    *,
    slot_name: str,
    provider: str,
    raw_value: str,
    priority: int,
    is_active: bool,
    admin_user: User,
    db: AsyncSession,
    endpoint_url: Optional[str] = None,
) -> Dict[str, Any]:
    clean_slot = normalize_slot_alias(slot_name)
    raw_prov = (provider or "").strip().lower()
    if raw_prov not in ("gemini", "groq", "openrouter", "sync"):
        raise ValueError("Nepodporovaný poskytovatel. Povolené hodnoty: gemini, groq, openrouter, sync.")
    clean_provider = normalize_vault_provider(raw_prov)
    clean_secret = raw_value.strip()
    if not clean_slot or not clean_secret:
        raise ValueError("slot_name a raw_value nesmí být prázdné.")
    if clean_provider == "gemini" and (any(ch.isspace() for ch in clean_secret) or len(clean_secret) < 10):
        raise ValueError("Neplatný formát Gemini API klíče (podporovány jsou formáty AIza i AQ.).")
    clean_endpoint = _validate_optional_endpoint_url(endpoint_url, clean_provider)

    masked = mask_secret(clean_secret)

    if is_mock_session(db):
        _guard_mock_in_prod("upsert_vault_key")
        existing = fs_get_doc("secret_vault", clean_slot) or {}
        entry_id = str(existing.get("id") or uuid.uuid4())
        existing_provider = str(existing.get("provider") or "").strip().lower()
        if existing and existing_provider and existing_provider != clean_provider:
            raise ValueError("Neměnný sloupec 'provider' existujícího trezorového slotu nelze změnit.")
        effective_provider = existing_provider or clean_provider
        aad = build_vault_aad(provider=effective_provider, entry_id=entry_id)
        encrypted = encrypt_secret(clean_secret, aad=aad)
        entry = {
            "id": entry_id,
            "slot_name": clean_slot,
            "provider": effective_provider,
            "encrypted_value": encrypted,
            "masked_preview": masked,
            "endpoint_url": clean_endpoint if endpoint_url is not None else existing.get("endpoint_url"),
            "is_active": bool(is_active),
            "priority": int(priority),
            "status": "ACTIVE" if is_active else "DISABLED",
            "fail_count": 0,
            "success_count": int(existing.get("success_count", 0)),
            "last_http_status": existing.get("last_http_status"),
            "last_error": None,
            "rotated_by": admin_user.email,
            "created_at": existing.get("created_at") or _now_iso(),
            "updated_at": _now_iso(),
        }
        fs_set_doc("secret_vault", clean_slot, entry, merge=False)
        await _record_admin_audit(
            db,
            admin_user.email,
            "VAULT_UPSERT_KEY",
            clean_slot,
            {"provider": effective_provider, "masked": mask_tail_only(clean_secret)},
        )
        await reload_runtime_key_pools(db)
        return _sanitize_vault_entry_public(entry)

    res = await db.execute(select(SecretVaultEntry).where(SecretVaultEntry.slot_name == clean_slot))
    row = res.scalar_one_or_none()
    if row:
        existing_provider = str(row.provider or "").strip().lower()
        if existing_provider and existing_provider != clean_provider:
            raise ValueError("Neměnný sloupec 'provider' existujícího trezorového slotu nelze změnit.")
        effective_provider = existing_provider or clean_provider
        aad = build_vault_aad(provider=effective_provider, entry_id=str(row.id))
        row.encrypted_value = encrypt_secret(clean_secret, aad=aad)
        row.masked_preview = masked
        if endpoint_url is not None:
            row.endpoint_url = clean_endpoint
        row.is_active = bool(is_active)
        row.priority = int(priority)
        row.status = "ACTIVE" if is_active else "DISABLED"
        row.fail_count = 0
        row.last_error = None
        row.rotated_by = admin_user.email
    else:
        entry_id = str(uuid.uuid4())
        aad = build_vault_aad(provider=clean_provider, entry_id=entry_id)
        row = SecretVaultEntry(
            id=entry_id,
            slot_name=clean_slot,
            provider=clean_provider,
            encrypted_value=encrypt_secret(clean_secret, aad=aad),
            masked_preview=masked,
            endpoint_url=clean_endpoint,
            is_active=bool(is_active),
            priority=int(priority),
            status="ACTIVE" if is_active else "DISABLED",
            rotated_by=admin_user.email,
        )
        db.add(row)

    await set_pg_rls_context(db, str(admin_user.id), str(admin_user.role or "ADMIN_OPERATOR"))
    await _record_admin_audit(
        db,
        admin_user.email,
        "VAULT_UPSERT_KEY",
        clean_slot,
        {"provider": clean_provider, "masked": mask_tail_only(clean_secret)},
    )
    await _commit_or_rollback(db)
    await db.refresh(row)
    await reload_runtime_key_pools(db)
    return _sanitize_vault_entry_public(
        {
            "id": row.id,
            "slot_name": row.slot_name,
            "provider": row.provider,
            "masked_preview": row.masked_preview,
            "endpoint_url": getattr(row, "endpoint_url", None),
            "is_active": row.is_active,
            "priority": row.priority,
            "status": row.status,
            "fail_count": row.fail_count,
            "success_count": row.success_count,
            "last_http_status": getattr(row, "last_http_status", None),
            "last_error": row.last_error,
            "rotated_by": row.rotated_by,
            "last_tested_at": row.last_tested_at.isoformat() if row.last_tested_at else None,
            "updated_at": row.updated_at.isoformat() if row.updated_at else None,
        }
    )


async def update_vault_key_meta(
    *,
    slot_name: str,
    is_active: Optional[bool],
    priority: Optional[int],
    admin_user: User,
    db: AsyncSession,
) -> Optional[Dict[str, Any]]:
    clean_slot = slot_name.strip().upper()
    if is_mock_session(db):
        _guard_mock_in_prod("update_vault_key_meta")
        existing = fs_get_doc("secret_vault", clean_slot)
        if not existing:
            return None
        if is_active is not None:
            existing["is_active"] = bool(is_active)
            existing["status"] = "ACTIVE" if is_active else "DISABLED"
        if priority is not None:
            existing["priority"] = int(priority)
        existing["rotated_by"] = admin_user.email
        existing["updated_at"] = _now_iso()
        fs_set_doc("secret_vault", clean_slot, existing, merge=False)
        await _record_admin_audit(db, admin_user.email, "VAULT_UPDATE_META", clean_slot, {"is_active": existing["is_active"], "priority": existing["priority"]})
        await reload_runtime_key_pools(db)
        return _sanitize_vault_entry_public(existing)

    await set_pg_rls_context(db, str(admin_user.id), str(admin_user.role or "ADMIN_OPERATOR"))
    res = await db.execute(select(SecretVaultEntry).where(SecretVaultEntry.slot_name == clean_slot))
    row = res.scalar_one_or_none()
    if not row:
        return None
    if is_active is not None:
        row.is_active = bool(is_active)
        row.status = "ACTIVE" if is_active else "DISABLED"
    if priority is not None:
        row.priority = int(priority)
    row.rotated_by = admin_user.email
    await _record_admin_audit(db, admin_user.email, "VAULT_UPDATE_META", clean_slot, {"is_active": row.is_active, "priority": row.priority})
    await _commit_or_rollback(db)
    await db.refresh(row)
    await reload_runtime_key_pools(db)
    return _sanitize_vault_entry_public(
        {
            "id": row.id,
            "slot_name": row.slot_name,
            "provider": row.provider,
            "masked_preview": row.masked_preview,
            "is_active": row.is_active,
            "priority": row.priority,
            "status": row.status,
            "fail_count": row.fail_count,
            "success_count": row.success_count,
            "last_error": row.last_error,
            "rotated_by": row.rotated_by,
            "last_tested_at": row.last_tested_at.isoformat() if row.last_tested_at else None,
            "updated_at": row.updated_at.isoformat() if row.updated_at else None,
        }
    )


async def delete_vault_key(slot_name: str, admin_user: User, db: AsyncSession) -> bool:
    clean_slot = slot_name.strip().upper()
    if is_mock_session(db):
        _guard_mock_in_prod("delete_vault_key")
        existing = fs_get_doc("secret_vault", clean_slot)
        if not existing:
            return False
        fs_delete_doc("secret_vault", clean_slot)
        await _record_admin_audit(db, admin_user.email, "VAULT_DELETE_KEY", clean_slot, {})
        await reload_runtime_key_pools(db)
        return True

    await set_pg_rls_context(db, str(admin_user.id), str(admin_user.role or "ADMIN_OPERATOR"))
    res = await db.execute(select(SecretVaultEntry).where(SecretVaultEntry.slot_name == clean_slot))
    row = res.scalar_one_or_none()
    if not row:
        return False
    await db.delete(row)
    await _record_admin_audit(db, admin_user.email, "VAULT_DELETE_KEY", clean_slot, {})
    await _commit_or_rollback(db)
    await reload_runtime_key_pools(db)
    return True


async def sync_vault_key_telemetry(
    db: Optional[AsyncSession],
    *,
    slot_name: str,
    success: bool,
    http_status: Optional[int] = None,
    error_detail: Optional[str] = None,
) -> None:
    """Atomicky zapisuje success_count, fail_count, last_http_status a last_tested_at pro daný slot v DB."""
    if db is None or not slot_name:
        return
    clean_slot = normalize_slot_alias(slot_name)
    now_dt = datetime.now(timezone.utc)
    if success:
        next_status = "ACTIVE"
        err_val = None
    elif http_status == 429:
        next_status = "RATE_LIMITED_429"
        err_val = (error_detail or "HTTP 429 Rate Limit")[:240]
    elif http_status == 402:
        next_status = "EXHAUSTED_402"
        err_val = (error_detail or "HTTP 402 Exhausted")[:240]
    elif http_status in (401, 403):
        next_status = "INVALID_KEY"
        err_val = (error_detail or f"HTTP {http_status}")[:240]
    else:
        next_status = "FAILED"
        err_val = (error_detail or f"HTTP {http_status or 'error'}")[:240]

    try:
        if is_mock_session(db):
            entry = fs_get_doc("secret_vault", clean_slot)
            if not entry:
                return
            entry["success_count"] = int(entry.get("success_count", 0)) + (1 if success else 0)
            entry["fail_count"] = int(entry.get("fail_count", 0)) + (0 if success else 1)
            entry["last_http_status"] = http_status if http_status is not None else (200 if success else entry.get("last_http_status"))
            entry["status"] = next_status
            entry["last_error"] = err_val
            entry["last_tested_at"] = now_dt.isoformat()
            fs_set_doc("secret_vault", clean_slot, entry, merge=False)
            return

        res = await db.execute(select(SecretVaultEntry).where(SecretVaultEntry.slot_name == clean_slot))
        row = res.scalar_one_or_none()
        if not row:
            return
        if success:
            row.success_count = int(row.success_count or 0) + 1
        else:
            row.fail_count = int(row.fail_count or 0) + 1
        row.last_http_status = http_status if http_status is not None else (200 if success else row.last_http_status)
        row.status = next_status
        row.last_error = err_val
        row.last_tested_at = now_dt
        await _commit_or_rollback(db)
    except Exception as exc:
        logger.warning("sync_vault_key_telemetry selhalo pro slot %s: %s", clean_slot, exc)


async def test_vault_key_connection(slot_name: str, admin_user: User, db: AsyncSession) -> Optional[Dict[str, Any]]:
    """Bezpečně otestuje dešifrovaný klíč ze serverového trezoru proti API poskytovatele (klíč neopustí backend)."""
    clean_slot = normalize_slot_alias(slot_name)
    if is_mock_session(db):
        _guard_mock_in_prod("test_vault_key_connection")
        entry = fs_get_doc("secret_vault", clean_slot) or fs_get_doc("secret_vault", slot_name.strip().upper())
        if not entry:
            return None
        entry_id = str(entry.get("id") or "")
        clean_slot = str(entry.get("slot_name") or clean_slot)
        encrypted_val = str(entry.get("encrypted_value", ""))
        provider = str(entry.get("provider", "")).lower()
        endpoint_url = entry.get("endpoint_url")
    else:
        res = await db.execute(select(SecretVaultEntry).where(SecretVaultEntry.slot_name == clean_slot))
        row = res.scalar_one_or_none()
        if not row and slot_name.strip().upper() != clean_slot:
            res = await db.execute(select(SecretVaultEntry).where(SecretVaultEntry.slot_name == slot_name.strip().upper()))
            row = res.scalar_one_or_none()
        if not row:
            return None
        entry_id = str(row.id)
        clean_slot = row.slot_name
        encrypted_val = row.encrypted_value
        provider = row.provider.lower()
        endpoint_url = getattr(row, "endpoint_url", None)

    aad = build_vault_aad(provider=provider, entry_id=entry_id)
    raw_val = decrypt_secret(encrypted_val, aad=aad)
    test_status = "VALID"
    detail = "Klíč je syntakticky platný a připraven."
    http_status: Optional[int] = None

    try:
        import httpx
    except ImportError:
        httpx = None  # type: ignore[assignment]

    if provider == "sync":
        test_status = "ACTIVE" if len(raw_val) >= 16 else "WEAK_KEY"
        http_status = 200 if test_status == "ACTIVE" else 400
        detail = "Synchronizační klíč úspěšně dešifrován z trezoru."
    elif httpx is not None:
        try:
            async with httpx.AsyncClient(timeout=6.0) as client:
                if provider == "gemini":
                    # Nativní Google Generative Language endpoint s x-goog-api-key (nikdy /v1beta/openai Bearer)
                    base = (endpoint_url or "https://generativelanguage.googleapis.com/v1beta/models").rstrip("/")
                    resp = await client.get(base, headers={"x-goog-api-key": raw_val})
                elif provider == "groq":
                    base = (endpoint_url or "https://api.groq.com/openai/v1/models").rstrip("/")
                    resp = await client.get(base, headers={"Authorization": f"Bearer {raw_val}"})
                elif provider == "openrouter":
                    base = (endpoint_url or "https://openrouter.ai/api/v1/models").rstrip("/")
                    resp = await client.get(base, headers={"Authorization": f"Bearer {raw_val}"})
                else:
                    resp = None

            if resp is not None:
                http_status = resp.status_code
                if resp.status_code == 200:
                    test_status = "ACTIVE"
                    detail = f"HTTP 200 OK ({provider})"
                elif resp.status_code == 429:
                    test_status = "RATE_LIMITED_429"
                    detail = "HTTP 429: Kvóta dočasně vyčerpána."
                elif resp.status_code == 402:
                    test_status = "EXHAUSTED_402"
                    detail = "HTTP 402: Vyčerpaný kredit."
                else:
                    test_status = "INVALID"
                    detail = f"HTTP {resp.status_code}"
        except Exception as exc:
            test_status = "NETWORK_ERROR"
            detail = f"Chyba sítě při testu: {str(exc)[:140]}"

    now_dt = datetime.now(timezone.utc)
    is_ok = test_status in ("ACTIVE", "VALID")
    if is_mock_session(db):
        entry["status"] = test_status
        entry["last_tested_at"] = now_dt.isoformat()
        entry["last_http_status"] = http_status
        entry["last_error"] = None if is_ok else detail
        entry["success_count"] = int(entry.get("success_count", 0)) + (1 if is_ok else 0)
        entry["fail_count"] = int(entry.get("fail_count", 0)) + (0 if is_ok else 1)
        fs_set_doc("secret_vault", clean_slot, entry, merge=False)
        sanitized = _sanitize_vault_entry_public(entry)
    else:
        await set_pg_rls_context(db, str(admin_user.id), str(admin_user.role or "ADMIN_OPERATOR"))
        row.status = test_status
        row.last_tested_at = now_dt
        row.last_http_status = http_status
        row.last_error = None if is_ok else detail
        if is_ok:
            row.success_count = int(row.success_count or 0) + 1
        else:
            row.fail_count = int(row.fail_count or 0) + 1
        await _commit_or_rollback(db)
        await db.refresh(row)
        sanitized = _sanitize_vault_entry_public(
            {
                "id": row.id,
                "slot_name": row.slot_name,
                "provider": row.provider,
                "masked_preview": row.masked_preview,
                "endpoint_url": getattr(row, "endpoint_url", None),
                "is_active": row.is_active,
                "priority": row.priority,
                "status": row.status,
                "fail_count": row.fail_count,
                "success_count": row.success_count,
                "last_http_status": getattr(row, "last_http_status", None),
                "last_error": row.last_error,
                "rotated_by": row.rotated_by,
                "last_tested_at": row.last_tested_at.isoformat() if row.last_tested_at else None,
                "updated_at": row.updated_at.isoformat() if row.updated_at else None,
            }
        )

    await _record_admin_audit(db, admin_user.email, "VAULT_TEST_KEY", clean_slot, {"status": test_status, "http_status": http_status})
    if not is_mock_session(db):
        await _commit_or_rollback(db)
    return {"entry": sanitized, "test_status": test_status, "http_status": http_status, "detail": detail}


async def list_models_admin(db: AsyncSession) -> List[Dict[str, Any]]:
    if is_mock_session(db):
        _guard_mock_in_prod("list_models_admin")
        items = fs_list_collection("model_registry") or list(DEFAULT_MODELS)
        items.sort(key=lambda m: int(m.get("priority", 100)))
        return [
            {
                **m,
                "is_available": bool(m.get("is_available", True)),
                "availability_reason": m.get("availability_reason"),
                "last_verified_at": m.get("last_verified_at"),
            }
            for m in items
        ]
    res = await db.execute(select(ModelRegistryEntry).order_by(ModelRegistryEntry.priority.asc()))
    return [
        {
            "model_id": m.model_id,
            "provider": m.provider,
            "display_name": m.display_name,
            "tier": m.tier,
            "capabilities_json": m.capabilities_json or [],
            "allowed_roles_json": m.allowed_roles_json or [],
            "priority": m.priority,
            "max_tokens": m.max_tokens,
            "is_enabled": m.is_enabled,
            "is_available": bool(getattr(m, "is_available", True)),
            "availability_reason": getattr(m, "availability_reason", None),
            "last_verified_at": m.last_verified_at.isoformat() if getattr(m, "last_verified_at", None) else None,
            "is_default_eco": m.is_default_eco,
            "is_default_pro": m.is_default_pro,
        }
        for m in res.scalars().all()
    ]


async def verify_model_registry_live(db: AsyncSession) -> Dict[str, Any]:
    """
    Živě ověří dostupnost modelů z `model_registry` proti skutečným endpointům poskytovatelů.
    Vyřazené nebo 404 modely označí `is_available = False` s důvodem (`not_found`).
    Bez nakonfigurovaného klíče označí sondu poskytovatele jako `UNVERIFIED_ENV`.
    """
    rows = await _load_all_vault_rows(db)
    provider_keys: Dict[str, str] = {}
    provider_endpoints: Dict[str, str] = {}
    for r in rows:
        if not r.get("is_active", True):
            continue
        prov = str(r.get("provider") or "").lower()
        if prov and prov not in provider_keys:
            try:
                aad = build_vault_aad(provider=prov, entry_id=str(r.get("id") or ""))
                raw_k = decrypt_secret(str(r.get("encrypted_value", "")), aad=aad)
                if raw_k:
                    provider_keys[prov] = raw_k
            except Exception as exc:
                logger.warning("Nelze dešifrovat klíč pro live ověření modelu (%s): %s", r.get("slot_name"), exc)
        if prov and r.get("endpoint_url") and prov not in provider_endpoints:
            provider_endpoints[prov] = str(r["endpoint_url"]).rstrip("/")

    if "gemini" not in provider_keys and key_pool.entries:
        provider_keys["gemini"] = key_pool.entries[0].raw_key

    try:
        import httpx
    except ImportError:
        httpx = None  # type: ignore[assignment]

    provider_reports: Dict[str, Dict[str, Any]] = {}
    discovered_ids: Dict[str, Optional[set[str]]] = {"gemini": None, "groq": None, "openrouter": None}

    if httpx is not None:
        async with httpx.AsyncClient(timeout=8.0) as client:
            if "gemini" in provider_keys:
                try:
                    resp = await client.get(
                        provider_endpoints.get("gemini", "https://generativelanguage.googleapis.com/v1beta/models"),
                        headers={"x-goog-api-key": provider_keys["gemini"]},
                    )
                    if resp.status_code == 200:
                        models_raw = resp.json().get("models") or []
                        ids = {str(item.get("name", "")).removeprefix("models/") for item in models_raw if item.get("name")}
                        discovered_ids["gemini"] = ids
                        provider_reports["gemini"] = {"status": "VERIFIED", "http_status": 200, "count": len(ids)}
                    else:
                        provider_reports["gemini"] = {"status": "HTTP_ERROR", "http_status": resp.status_code}
                except Exception as exc:
                    provider_reports["gemini"] = {"status": "UNREACHABLE", "detail": str(exc)[:120]}
            else:
                provider_reports["gemini"] = {"status": "UNVERIFIED_ENV"}

            if "groq" in provider_keys:
                try:
                    resp = await client.get(
                        provider_endpoints.get("groq", "https://api.groq.com/openai/v1/models"),
                        headers={"Authorization": f"Bearer {provider_keys['groq']}"},
                    )
                    if resp.status_code == 200:
                        ids = {str(item.get("id", "")) for item in (resp.json().get("data") or []) if item.get("id")}
                        discovered_ids["groq"] = ids
                        provider_reports["groq"] = {"status": "VERIFIED", "http_status": 200, "count": len(ids)}
                    else:
                        provider_reports["groq"] = {"status": "HTTP_ERROR", "http_status": resp.status_code}
                except Exception as exc:
                    provider_reports["groq"] = {"status": "UNREACHABLE", "detail": str(exc)[:120]}
            else:
                provider_reports["groq"] = {"status": "UNVERIFIED_ENV"}

            if "openrouter" in provider_keys:
                try:
                    resp = await client.get(
                        provider_endpoints.get("openrouter", "https://openrouter.ai/api/v1/models"),
                        headers={"Authorization": f"Bearer {provider_keys['openrouter']}"},
                    )
                    if resp.status_code == 200:
                        ids = {str(item.get("id", "")) for item in (resp.json().get("data") or []) if item.get("id")}
                        discovered_ids["openrouter"] = ids
                        provider_reports["openrouter"] = {"status": "VERIFIED", "http_status": 200, "count": len(ids)}
                    else:
                        provider_reports["openrouter"] = {"status": "HTTP_ERROR", "http_status": resp.status_code}
                except Exception as exc:
                    provider_reports["openrouter"] = {"status": "UNREACHABLE", "detail": str(exc)[:120]}
            else:
                provider_reports["openrouter"] = {"status": "UNVERIFIED_ENV"}
    else:
        for p in ("gemini", "groq", "openrouter"):
            provider_reports[p] = {"status": "UNVERIFIED_ENV"}

    now_dt = datetime.now(timezone.utc)
    now_iso = now_dt.isoformat()
    models_out: List[Dict[str, Any]] = []

    if is_mock_session(db):
        _guard_mock_in_prod("verify_model_registry_live")
        current_models = fs_list_collection("model_registry") or list(DEFAULT_MODELS)
        for m in current_models:
            prov = str(m.get("provider", "gemini")).lower()
            model_id = str(m.get("model_id", ""))
            ids_set = discovered_ids.get(prov)
            if ids_set is not None:
                if model_id in ids_set:
                    m["is_available"] = True
                    m["availability_reason"] = None
                else:
                    m["is_available"] = False
                    m["availability_reason"] = "not_found"
                    m["is_default_eco"] = False
                    m["is_default_pro"] = False
            m["last_verified_at"] = now_iso
            fs_set_doc("model_registry", model_id, m, merge=False)
            models_out.append(m)
    else:
        res = await db.execute(select(ModelRegistryEntry).order_by(ModelRegistryEntry.priority.asc()))
        db_models = res.scalars().all()
        for row in db_models:
            prov = str(row.provider or "gemini").lower()
            ids_set = discovered_ids.get(prov)
            if ids_set is not None:
                if row.model_id in ids_set:
                    row.is_available = True
                    row.availability_reason = None
                else:
                    row.is_available = False
                    row.availability_reason = "not_found"
                    row.is_default_eco = False
                    row.is_default_pro = False
            row.last_verified_at = now_dt
            models_out.append(
                {
                    "model_id": row.model_id,
                    "provider": row.provider,
                    "display_name": row.display_name,
                    "is_available": bool(row.is_available),
                    "availability_reason": row.availability_reason,
                    "last_verified_at": now_iso,
                }
            )
        await _commit_or_rollback(db)

    try:
        from backend.app.llm_cascade import get_llm_cascade

        get_llm_cascade().sync_unavailable_models(models_out)
    except Exception:
        pass

    return {
        "verified_at": now_iso,
        "providers": provider_reports,
        "models": models_out,
    }


async def upsert_model_entry(model_data: Dict[str, Any], admin_user: User, db: AsyncSession) -> Dict[str, Any]:
    model_id = str(model_data["model_id"]).strip()
    provider_val = str(model_data.get("provider", "gemini")).strip().lower()
    tier_val = str(model_data.get("tier", "eco")).strip().lower()
    if _is_disallowed_model(model_id, provider_val, tier_val):
        raise ValueError(f"Lokální nebo vyřazený model '{model_id}' ({provider_val}) není podporován.")
    is_available_val = bool(model_data.get("is_available", True))
    if not is_available_val and (model_data.get("is_default_eco") or model_data.get("is_default_pro")):
        raise ValueError(f"Nedostupný model '{model_id}' nelze nastavit jako výchozí.")

    if is_mock_session(db):
        _guard_mock_in_prod("upsert_model_entry")
        existing = fs_get_doc("model_registry", model_id) or {}
        merged = {
            **existing,
            **model_data,
            "model_id": model_id,
            "is_available": is_available_val,
            "updated_at": _now_iso(),
        }
        fs_set_doc("model_registry", model_id, merged, merge=False)
        await _record_admin_audit(db, admin_user.email, "CONFIG_UPSERT_MODEL", model_id, {"is_enabled": merged.get("is_enabled", True)})
        return merged

    row = await db.get(ModelRegistryEntry, model_id)
    if not row:
        row = ModelRegistryEntry(
            model_id=model_id,
            provider=str(model_data.get("provider", "gemini")),
            display_name=str(model_data.get("display_name", model_id)),
            tier=str(model_data.get("tier", "eco")),
            capabilities_json=model_data.get("capabilities_json") or model_data.get("capabilities") or ["text"],
            allowed_roles_json=model_data.get("allowed_roles_json") or model_data.get("allowed_roles") or ["STANDARD_USER", "AUDITOR", "ADMIN_OPERATOR"],
            priority=int(model_data.get("priority", 100)),
            max_tokens=int(model_data.get("max_tokens", 4096)),
            is_enabled=bool(model_data.get("is_enabled", True)),
            is_available=is_available_val,
            availability_reason=model_data.get("availability_reason"),
            is_default_eco=bool(model_data.get("is_default_eco", False)),
            is_default_pro=bool(model_data.get("is_default_pro", False)),
        )
        db.add(row)
    else:
        for attr in ("provider", "display_name", "tier"):
            if attr in model_data:
                setattr(row, attr, str(model_data[attr]))
        if "capabilities_json" in model_data or "capabilities" in model_data:
            row.capabilities_json = model_data.get("capabilities_json") or model_data.get("capabilities")
        if "allowed_roles_json" in model_data or "allowed_roles" in model_data:
            row.allowed_roles_json = model_data.get("allowed_roles_json") or model_data.get("allowed_roles")
        for attr in ("priority", "max_tokens"):
            if attr in model_data:
                setattr(row, attr, int(model_data[attr]))
        for attr in ("is_enabled", "is_available", "is_default_eco", "is_default_pro"):
            if attr in model_data:
                setattr(row, attr, bool(model_data[attr]))
        if "availability_reason" in model_data:
            row.availability_reason = model_data.get("availability_reason")
    await set_pg_rls_context(db, str(admin_user.id), str(admin_user.role or "ADMIN_OPERATOR"))
    await _record_admin_audit(
        db,
        admin_user.email,
        "CONFIG_UPSERT_MODEL",
        model_id,
        {
            "is_enabled": row.is_enabled,
            "is_available": bool(getattr(row, "is_available", True)),
            "availability_reason": getattr(row, "availability_reason", None),
        },
    )
    await _commit_or_rollback(db)
    try:
        from backend.app.llm_cascade import get_llm_cascade

        get_llm_cascade().set_model_availability(
            provider=row.provider,
            model_id=row.model_id,
            is_available=bool(getattr(row, "is_available", True)) and bool(row.is_enabled),
            reason=getattr(row, "availability_reason", None),
        )
    except Exception:
        pass
    return {
        "model_id": row.model_id,
        "provider": row.provider,
        "display_name": row.display_name,
        "tier": row.tier,
        "capabilities_json": row.capabilities_json,
        "allowed_roles_json": row.allowed_roles_json,
        "priority": row.priority,
        "max_tokens": row.max_tokens,
        "is_enabled": row.is_enabled,
        "is_available": bool(getattr(row, "is_available", True)),
        "availability_reason": getattr(row, "availability_reason", None),
        "last_verified_at": row.last_verified_at.isoformat() if getattr(row, "last_verified_at", None) else None,
        "is_default_eco": row.is_default_eco,
        "is_default_pro": row.is_default_pro,
    }


async def list_prompt_policies_admin(db: AsyncSession) -> List[Dict[str, Any]]:
    if is_mock_session(db):
        _guard_mock_in_prod("list_prompt_policies_admin")
        items = fs_list_collection("prompt_policies") or list(DEFAULT_PROMPT_POLICIES)
        items.sort(key=lambda p: (str(p.get("category", "")), str(p.get("policy_key", ""))))
        return items
    res = await db.execute(select(PromptPolicyEntry).order_by(PromptPolicyEntry.category.asc(), PromptPolicyEntry.policy_key.asc()))
    return [
        {
            "policy_key": p.policy_key,
            "category": p.category,
            "title": p.title,
            "content_text": p.content_text,
            "config_json": p.config_json or {},
            "version": p.version,
            "is_active": p.is_active,
            "min_role": p.min_role,
            "updated_by": p.updated_by,
        }
        for p in res.scalars().all()
    ]


def _validate_prompt_policy_payload(policy_key: str, category: str, title: str, config_json: Any) -> None:
    allowed_categories = {"system_prompt", "persona", "defense_rule"}
    if category not in allowed_categories:
        raise ValueError(f"Nepovolená kategorie politiky '{category}'. Povolené: {sorted(allowed_categories)}.")
    if not title or len(title.strip()) < 2:
        raise ValueError("Název politiky (title) nesmí být prázdný.")
    if config_json is not None and not isinstance(config_json, dict):
        raise ValueError("Pole config_json musí být platný JSON objekt (slovník).")
    cfg = config_json or {}
    if policy_key == "gatekeeper_thresholds" and "block_entropy_threshold" in cfg:
        thr = cfg["block_entropy_threshold"]
        if not isinstance(thr, (int, float)) or not (0.0 <= float(thr) <= 5.0):
            raise ValueError("gatekeeper_thresholds.block_entropy_threshold musí být číslo v intervalu 0.0 až 5.0.")
    if policy_key == "legal_ocr_rules" and "flag_keywords" in cfg:
        if not isinstance(cfg["flag_keywords"], list) or not all(isinstance(x, str) for x in cfg["flag_keywords"]):
            raise ValueError("legal_ocr_rules.flag_keywords musí být pole textových řetězců.")


async def upsert_prompt_policy(
    policy_key: str,
    patch: Dict[str, Any],
    admin_user: User,
    db: AsyncSession,
) -> Dict[str, Any]:
    clean_key = policy_key.strip()
    if not clean_key:
        raise ValueError("policy_key nesmí být prázdný.")
    if is_mock_session(db):
        _guard_mock_in_prod("upsert_prompt_policy")
        existing = fs_get_doc("prompt_policies", clean_key) or {
            "policy_key": clean_key,
            "category": patch.get("category", "system_prompt"),
            "title": patch.get("title", clean_key),
            "content_text": "",
            "config_json": {},
            "version": 0,
            "is_active": True,
            "min_role": "STANDARD_USER",
        }
        next_cat = str(patch.get("category") if patch.get("category") is not None else existing.get("category", "system_prompt"))
        next_title = str(patch.get("title") if patch.get("title") is not None else existing.get("title", clean_key))
        next_cfg = patch.get("config_json") if "config_json" in patch and patch["config_json"] is not None else existing.get("config_json", {})
        _validate_prompt_policy_payload(clean_key, next_cat, next_title, next_cfg)
        for field in ("category", "title", "content_text", "config_json", "is_active", "min_role"):
            if field in patch and patch[field] is not None:
                existing[field] = patch[field]
        existing["version"] = int(existing.get("version", 0)) + 1
        existing["updated_by"] = admin_user.email
        existing["updated_at"] = _now_iso()
        fs_set_doc("prompt_policies", clean_key, existing, merge=False)
        await _record_admin_audit(db, admin_user.email, "CONFIG_UPSERT_PROMPT", clean_key, {"version": existing["version"]})
        return existing

    row = await db.get(PromptPolicyEntry, clean_key)
    next_cat = str(patch.get("category") or (row.category if row else "system_prompt"))
    next_title = str(patch.get("title") or (row.title if row else clean_key))
    next_cfg = patch.get("config_json") if "config_json" in patch and patch["config_json"] is not None else (row.config_json if row else {})
    _validate_prompt_policy_payload(clean_key, next_cat, next_title, next_cfg)

    if not row:
        row = PromptPolicyEntry(
            policy_key=clean_key,
            category=next_cat,
            title=next_title,
            content_text=str(patch.get("content_text") or ""),
            config_json=next_cfg or {},
            version=1,
            is_active=bool(patch.get("is_active", True)),
            min_role=str(patch.get("min_role") or "STANDARD_USER"),
            updated_by=admin_user.email,
        )
        db.add(row)
    else:
        for attr in ("category", "title", "content_text", "min_role"):
            if attr in patch and patch[attr] is not None:
                setattr(row, attr, str(patch[attr]))
        if "config_json" in patch and patch["config_json"] is not None:
            row.config_json = patch["config_json"]
        if "is_active" in patch and patch["is_active"] is not None:
            row.is_active = bool(patch["is_active"])
        row.version = int(row.version or 0) + 1
        row.updated_by = admin_user.email

    await set_pg_rls_context(db, str(admin_user.id), str(admin_user.role or "ADMIN_OPERATOR"))
    await _record_admin_audit(db, admin_user.email, "CONFIG_UPSERT_PROMPT", clean_key, {"version": row.version})
    await _commit_or_rollback(db)
    return {
        "policy_key": row.policy_key,
        "category": row.category,
        "title": row.title,
        "content_text": row.content_text,
        "config_json": row.config_json or {},
        "version": row.version,
        "is_active": row.is_active,
        "min_role": row.min_role,
        "updated_by": row.updated_by,
    }


async def get_all_runtime_flags_admin(db: AsyncSession) -> Dict[str, Any]:
    cfg_map = await _load_runtime_config_map(db)
    return {k: v.get("value_json", {}) for k, v in cfg_map.items()}


async def update_runtime_config_section(
    section_key: str,
    value_patch: Dict[str, Any],
    admin_user: User,
    db: AsyncSession,
) -> Dict[str, Any]:
    if is_mock_session(db):
        _guard_mock_in_prod("update_runtime_config_section")
        existing = fs_get_doc("runtime_config", section_key) or {
            "key": section_key,
            "value_json": {},
            "description": "",
            "is_public_preauth": section_key == "client_gate",
            "version": 0,
        }
        cur_val = dict(existing.get("value_json") or {})
        cur_val.update(value_patch)
        existing["value_json"] = cur_val
        existing["version"] = int(existing.get("version", 0)) + 1
        existing["updated_by"] = admin_user.email
        existing["updated_at"] = _now_iso()
        fs_set_doc("runtime_config", section_key, existing, merge=False)
        await _record_admin_audit(db, admin_user.email, "CONFIG_UPDATE_FLAGS", section_key, {"version": existing["version"]})
        if section_key == "cascade_routing":
            await reload_runtime_key_pools(db)
        return existing["value_json"]

    row = await db.get(RuntimeConfigEntry, section_key)
    if not row:
        row = RuntimeConfigEntry(
            key=section_key,
            value_json=dict(value_patch),
            is_public_preauth=(section_key == "client_gate"),
            updated_by=admin_user.email,
            version=1,
        )
        db.add(row)
    else:
        merged = dict(row.value_json or {})
        merged.update(value_patch)
        row.value_json = merged
        row.version = int(row.version or 0) + 1
        row.updated_by = admin_user.email

    await set_pg_rls_context(db, str(admin_user.id), str(admin_user.role or "ADMIN_OPERATOR"))
    await _record_admin_audit(db, admin_user.email, "CONFIG_UPDATE_FLAGS", section_key, {"version": row.version})
    await _commit_or_rollback(db)
    if section_key == "cascade_routing":
        await reload_runtime_key_pools(db)
    return row.value_json or {}


async def _persist_cascade_routing_patch(
    patch: Dict[str, Any],
    admin_user: User,
    db: AsyncSession,
    audit_action: str,
    audit_target: str,
) -> Dict[str, Any]:
    if is_mock_session(db):
        _guard_mock_in_prod("persist_cascade_routing_patch")
        existing = fs_get_doc("runtime_config", "cascade_routing") or {
            "key": "cascade_routing",
            "value_json": dict(DEFAULT_RUNTIME_CONFIGS[3]["value_json"]),
            "description": DEFAULT_RUNTIME_CONFIGS[3]["description"],
            "is_public_preauth": False,
            "version": 0,
        }
        cur_val = dict(existing.get("value_json") or {})
        cur_val.update(patch)
        existing["value_json"] = cur_val
        existing["version"] = int(existing.get("version", 0)) + 1
        existing["updated_by"] = admin_user.email
        existing["updated_at"] = _now_iso()
        fs_set_doc("runtime_config", "cascade_routing", existing, merge=False)
        await _record_admin_audit(db, admin_user.email, audit_action, audit_target, patch)
        return cur_val

    row = await db.get(RuntimeConfigEntry, "cascade_routing")
    if not row:
        merged = dict(DEFAULT_RUNTIME_CONFIGS[3]["value_json"])
        merged.update(patch)
        row = RuntimeConfigEntry(
            key="cascade_routing",
            value_json=merged,
            description=DEFAULT_RUNTIME_CONFIGS[3]["description"],
            is_public_preauth=False,
            updated_by=admin_user.email,
            version=1,
        )
        db.add(row)
    else:
        merged = dict(row.value_json or {})
        merged.update(patch)
        row.value_json = merged
        row.version = int(row.version or 0) + 1
        row.updated_by = admin_user.email
    await set_pg_rls_context(db, str(admin_user.id), str(admin_user.role or "ADMIN_OPERATOR"))
    await _record_admin_audit(db, admin_user.email, audit_action, audit_target, patch)
    await _commit_or_rollback(db)
    return dict(row.value_json or {})


async def update_vault_sequence_control(
    *,
    action: str,
    slot_name: Optional[str],
    mode: Optional[str],
    execution_model: Optional[str],
    allow_failover: Optional[bool],
    admin_user: User,
    db: AsyncSession,
) -> Dict[str, Any]:
    """
    Ovládání 3-klíčové sekvence (AUTO / MANUAL / NEXT / SET_SLOT / RESET_STATUSES)
    a exekučního modelu přímo z Admin Hubu nebo Nastavení administrátora.
    """
    from backend.security.rate_limit_guard import validate_model_against_registry

    clean_action = (action or "SET_EXECUTION_CONFIG").strip().upper()
    clean_slot = slot_name.strip().upper().replace(" ", "_") if slot_name else None
    clean_mode = mode.strip().upper() if mode else None
    if clean_mode and clean_mode not in ("AUTO", "MANUAL"):
        raise ValueError(f"Neplatný režim sekvence klíčů: {mode}")

    validated_exec_model: Optional[str] = None
    if execution_model and execution_model.strip():
        validated_exec_model = await validate_model_against_registry(
            execution_model.strip(),
            "ADMIN_OPERATOR",
            db,
        )

    cascade_patch: Dict[str, Any] = {}
    if allow_failover is not None:
        cascade_patch["allow_failover_on_manual"] = bool(allow_failover)
        key_pool.allow_failover_on_manual = bool(allow_failover)

    if validated_exec_model:
        cascade_patch["execution_model"] = validated_exec_model
        if validated_exec_model.startswith("gemini"):
            cascade_patch["gemini_model"] = validated_exec_model

    if clean_action == "SET_SLOT":
        if not clean_slot:
            raise ValueError("Pro akci SET_SLOT je vyžadován název slotu (slot_name).")
        target_mode = clean_mode or "MANUAL"
        try:
            selected = key_pool.select_slot(clean_slot, mode=target_mode, allow_failover=allow_failover)
        except KeyError as exc:
            raise KeyError(str(exc)) from exc
        cascade_patch["key_rotation_mode"] = key_pool.key_mode
        cascade_patch["pinned_key_slot"] = selected.name if key_pool.key_mode == "MANUAL" else None

    elif clean_action == "NEXT":
        if clean_mode:
            key_pool.set_mode(clean_mode, allow_failover=allow_failover)
        rotated = key_pool.rotate_next_slot(reason="ADMIN_MANUAL_ROTATE")
        if rotated is None:
            raise KeyError("V aktivním fondu není žádný Gemini klíč pro rotaci.")
        cascade_patch["key_rotation_mode"] = key_pool.key_mode
        cascade_patch["pinned_key_slot"] = key_pool.pinned_slot

    elif clean_action == "SET_MODE":
        target_mode = clean_mode or ("MANUAL" if clean_slot else "AUTO")
        try:
            key_pool.set_mode(target_mode, pinned_slot=clean_slot, allow_failover=allow_failover)
        except KeyError as exc:
            raise KeyError(str(exc)) from exc
        cascade_patch["key_rotation_mode"] = key_pool.key_mode
        cascade_patch["pinned_key_slot"] = key_pool.pinned_slot

    elif clean_action == "RESET_STATUSES":
        key_pool.reset_all_statuses()
        cascade_inst = get_llm_cascade()
        for breaker in cascade_inst.breakers.values():
            breaker.record_success()
        for mb in cascade_inst.model_breakers.values():
            mb.record_success()
        cascade_inst.skipped_models.clear()
        cascade_patch["key_rotation_mode"] = key_pool.key_mode
        cascade_patch["pinned_key_slot"] = key_pool.pinned_slot

    elif clean_action == "SET_EXECUTION_CONFIG":
        if clean_mode:
            try:
                key_pool.set_mode(clean_mode, pinned_slot=clean_slot, allow_failover=allow_failover)
            except KeyError as exc:
                raise KeyError(str(exc)) from exc
            cascade_patch["key_rotation_mode"] = key_pool.key_mode
            cascade_patch["pinned_key_slot"] = key_pool.pinned_slot
        elif clean_slot:
            try:
                selected = key_pool.select_slot(clean_slot, mode="MANUAL", allow_failover=allow_failover)
            except KeyError as exc:
                raise KeyError(str(exc)) from exc
            cascade_patch["key_rotation_mode"] = key_pool.key_mode
            cascade_patch["pinned_key_slot"] = selected.name
    else:
        raise ValueError(f"Nepodporovaná akce sekvence klíčů: {action}")

    updated_cfg = await _persist_cascade_routing_patch(
        cascade_patch,
        admin_user,
        db,
        audit_action="VAULT_SEQUENCE_UPDATE",
        audit_target=clean_slot or clean_action,
    )

    active_entry = key_pool.get_active_entry()
    cascade_router = get_llm_cascade()
    cascade_router.reload_from_vault(
        {
            "gemini_entries": [(e.name, e.raw_key) for e in key_pool.entries],
            "gemini_key": active_entry.raw_key if active_entry else cascade_router.gemini_key,
            "gemini_model": updated_cfg.get("gemini_model") or cascade_router.gemini_model,
            "execution_model": updated_cfg.get("execution_model") or cascade_router.execution_model,
            "key_rotation_mode": key_pool.key_mode,
            "pinned_key_slot": key_pool.pinned_slot,
            "active_key_slot": active_entry.name if active_entry else None,
            "allow_failover_on_manual": key_pool.allow_failover_on_manual,
            "reset_breakers": clean_action in ("RESET_STATUSES", "SET_SLOT", "NEXT"),
        }
    )

    exec_config = await get_admin_execution_config(db)
    keys = await list_vault_keys_masked(db)
    vault_snapshot = await build_vault_snapshot(db, user=admin_user)
    return {
        "status": "success",
        "action": clean_action,
        "admin_execution_config": exec_config,
        "pool_runtime": exec_config["pool_runtime"],
        "keys": keys,
        "vault_snapshot": vault_snapshot,
    }
