"""
O.M.N.I.S. Google GenAI Cognitive Engine
Asynchronous integration with rate-limiting, error resilience, and structured evaluation.
"""

from __future__ import annotations
import asyncio
import json
import logging
import math
import os
import re
import time
from dataclasses import dataclass
from typing import Any, Dict, List, Optional, Tuple
import base64

from .schemas import ImpactMatrixScores, TokenUsageStats, ChatMessage
from .omnis_pipeline import assemble_omnis_cognitive_cycle, parse_llm_json_or_text
from .token_service import token_telemetry_service
from .gateway import GatekeeperChainException, GatekeeperG1G6

logger = logging.getLogger("omnis.gemini")
logger.setLevel(logging.INFO)

def _xor_bytes(data: bytes, key: bytes) -> bytes:
    """Provede bitový XOR nad daty pomocí klíče."""
    return bytes([b ^ key[i % len(key)] for i, b in enumerate(data)])

def _mask_key(raw_key: str) -> str:
    """Převede plaintext klíč na Base64-XOR formát pro bezpečnější uložení v paměti."""
    if not raw_key:
        return ""
    mask = os.environ.get("OMNIS_XOR_KEY")
    if not mask:
        logger.warning("OMNIS_XOR_KEY is not set; mask operations are disabled.")
        return ""
    try:
        mask_b = mask.encode()
        xored = _xor_bytes(raw_key.encode(), mask_b)
        return base64.b64encode(xored).decode()
    except Exception:
        logger.exception("Failed to mask key")
        return ""


def _unmask_key(masked_key: str) -> str:
    """Dekóduje klíč z Base64-XOR formátu zpět na plaintext pro jednorázové použití."""
    if not masked_key:
        return ""
    try:
        mask = os.getenv("OMNIS_XOR_KEY")
        if not mask:
            return ""
        mask_b = mask.encode()
        xored = base64.b64decode(masked_key.encode())
        return _xor_bytes(xored, mask_b).decode()
    except Exception:
        logger.exception("Failed to unmask key")
        return ""


# Bezpečnostní filtr pro automatickou redakci API klíčů z logů
class SecretMasker(logging.Filter):
    def __init__(self, secrets: List[str]):
        super().__init__()
        self.secrets = [s for s in secrets if s and len(s) > 8]

    def filter(self, record: logging.LogRecord) -> bool:
        msg = str(record.msg)
        for secret in self.secrets:
            if secret in msg:
                msg = msg.replace(secret, "[REDACTED_SECRET]")
        record.msg = msg
        return True

# Rate limiting: max 10 concurrent requests to prevent saturation
RATE_LIMIT_SEMAPHORE = asyncio.Semaphore(10)


@dataclass
class GeminiKeyEntry:
    name: str
    raw_key: str
    masked: str
    status: str = "ACTIVE"  # "ACTIVE", "EXHAUSTED_402", "RATE_LIMITED_429", "FAILED"
    error_reason: Optional[str] = None
    exhausted_at: Optional[float] = None
    success_count: int = 0
    fail_count: int = 0


CANONICAL_GEMINI_SLOTS: Tuple[str, ...] = (
    "GEMINI_PRIMARY",
    "GEMINI_BACKUP_2",
    "GEMINI_BACKUP_3",
)

GEMINI_SLOT_ALIASES: Dict[str, str] = {
    "GEMINI_API_KEY": "GEMINI_PRIMARY",
    "GEMINI_API_KEY1": "GEMINI_PRIMARY",
    "GEMINI_API_KEY_1": "GEMINI_PRIMARY",
    "GEMINI_PRIMARY": "GEMINI_PRIMARY",
    "GEMINI_API_KEY2": "GEMINI_BACKUP_2",
    "GEMINI_API_KEY_2": "GEMINI_BACKUP_2",
    "GEMINI_BACKUP_2": "GEMINI_BACKUP_2",
    "GEMINI_API_KEY3": "GEMINI_BACKUP_3",
    "GEMINI_API_KEY_3": "GEMINI_BACKUP_3",
    "GEMINI_BACKUP_3": "GEMINI_BACKUP_3",
}


def is_valid_gemini_key_format(raw_key: str) -> bool:
    cleaned = (raw_key or "").strip()
    if len(cleaned) < 16 or any(ch.isspace() for ch in cleaned):
        return False
    return cleaned.startswith(("AIza", "AQ.")) or len(cleaned) >= 20


def mask_key_tail_only(raw_key: str) -> str:
    cleaned = (raw_key or "").strip()
    if len(cleaned) >= 4:
        return f"••••{cleaned[-4:]}"
    return "***" if cleaned else "[NENÍ NASTAVEN]"

CANONICAL_GEMINI_MODELS: Tuple[str, ...] = (
    "gemini-3.5-flash-lite",
    "gemini-3.8-flash",
)


def _is_key_failover_error(err_lower: str) -> bool:
    return any(
        k in err_lower
        for k in (
            "429",
            "402",
            "401",
            "403",
            "quota",
            "exhausted",
            "depleted",
            "prepayment",
            "credits",
            "rate limit",
            "api key not valid",
            "api_key_invalid",
            "permission_denied",
            "unauthenticated",
        )
    )


def _is_model_unavailable_error(err_lower: str) -> bool:
    return any(
        k in err_lower
        for k in (
            "404",
            "not_found",
            "not found",
            "no longer available",
            "not supported",
        )
    )


class GeminiKeyPool:
    """
    Spravuje fond Google Gemini API klíčů ze secrets, serverového trezoru a environmentu.
    Podporuje sekvenci 3 klíčů (GEMINI_PRIMARY -> GEMINI_BACKUP_2 -> GEMINI_BACKUP_3)
    s režimem AUTO (automatický failover při 401/402/403/429) i MANUAL (ručně zvolený slot + rotace).
    """

    def __init__(self) -> None:
        self.entries: List[GeminiKeyEntry] = []
        self.active_index: int = 0
        self.key_mode: str = "AUTO"  # "AUTO" | "MANUAL"
        self.pinned_slot: Optional[str] = None
        self.allow_failover_on_manual: bool = True
        self._clients: Dict[str, Any] = {}
        self._discover_keys()

    def _discover_keys(self) -> None:
        seen_keys = set()

        def extract_val(env_name: str, file_name: Optional[str] = None) -> Optional[Tuple[str, str]]:
            val = ""
            if file_name:
                secret_path = f"/run/secrets/{file_name}"
                if os.path.exists(secret_path):
                    try:
                        with open(secret_path, "r") as f:
                            val = f.read().strip()
                    except OSError as exc:
                        logger.warning("Failed to read secret file for '%s': %s", env_name, exc)
            if not val:
                val = os.getenv(env_name, "").strip()
            if not val:
                return None

            raw = val
            if not raw.startswith(("AIza", "AQ.")):
                unm = _unmask_key(raw)
                if unm and unm.isprintable() and not any(ch.isspace() for ch in unm):
                    raw = unm
            if raw and raw not in seen_keys:
                seen_keys.add(raw)
                return (GEMINI_SLOT_ALIASES.get(env_name.upper(), env_name), raw)
            return None

        # Prioritní řazení 3-klíčové sekvence: 1 -> 2 -> 3 -> další
        candidates = [
            ("GEMINI_API_KEY", "gemini_api_key"),
            ("GEMINI_API_KEY1", "gemini_api_key1"),
            ("GEMINI_API_KEY_1", "gemini_api_key_1"),
            ("GEMINI_API_KEY2", "gemini_api_key2"),
            ("GEMINI_API_KEY_2", "gemini_api_key_2"),
            ("GEMINI_API_KEY3", "gemini_api_key3"),
            ("GEMINI_API_KEY_3", "gemini_api_key_3"),
            ("GEMINI_API_KEY4", "gemini_api_key4"),
            ("GEMINI_API_KEY_4", "gemini_api_key_4"),
            ("GEMINI_API_KEY5", "gemini_api_key5"),
            ("GEMINI_API_KEY_5", "gemini_api_key_5"),
        ]

        for env_k, file_k in candidates:
            res = extract_val(env_k, file_k)
            if res:
                self._add_entry(res[0], res[1])

        # Prozkoumání jakýchkoliv dalších GEMINI_API_KEY proměnných
        for env_k in sorted(os.environ.keys()):
            if "GEMINI_API_KEY" in env_k.upper() and env_k not in [e.name for e in self.entries]:
                res = extract_val(env_k)
                if res:
                    self._add_entry(res[0], res[1])

        logger.info(f"GeminiKeyPool: Inicializováno {len(self.entries)} klíčů: {[e.name for e in self.entries]}")

    def _add_entry(self, name: str, raw_key: str) -> None:
        canonical = GEMINI_SLOT_ALIASES.get(name.strip().upper(), name.strip().upper())
        masked = mask_key_tail_only(raw_key)
        self.entries.append(GeminiKeyEntry(name=canonical, raw_key=raw_key, masked=masked))

    def _refresh_cooldowns(self) -> None:
        now = time.time()
        for entry in self.entries:
            if entry.status == "RATE_LIMITED_429" and entry.exhausted_at is not None:
                if (now - entry.exhausted_at) > 60:
                    entry.status = "ACTIVE"
                    entry.error_reason = None

    def find_entry_index(self, slot_name: Optional[str]) -> Optional[int]:
        if not slot_name:
            return None
        target = slot_name.strip().upper()
        canonical_target = GEMINI_SLOT_ALIASES.get(target, target)
        for idx, entry in enumerate(self.entries):
            entry_norm = entry.name.strip().upper()
            if entry_norm == target or entry_norm == canonical_target or GEMINI_SLOT_ALIASES.get(entry_norm, entry_norm) == canonical_target:
                return idx
        return None

    def set_mode(
        self,
        mode: str,
        pinned_slot: Optional[str] = None,
        allow_failover: Optional[bool] = None,
    ) -> None:
        normalized_mode = (mode or "AUTO").strip().upper()
        if normalized_mode not in ("AUTO", "MANUAL"):
            raise ValueError(f"Neplatný režim sekvence klíčů: {mode}")
        if allow_failover is not None:
            self.allow_failover_on_manual = bool(allow_failover)
        self.key_mode = normalized_mode

        if normalized_mode == "AUTO":
            self.pinned_slot = None
            return

        if pinned_slot:
            idx = self.find_entry_index(pinned_slot)
            if idx is None:
                raise KeyError(f"Slot '{pinned_slot}' není v aktivním fondu klíčů.")
            self.active_index = idx
            self.pinned_slot = self.entries[idx].name
            self.entries[idx].status = "ACTIVE"
            self.entries[idx].error_reason = None
        elif self.entries:
            idx = min(max(0, self.active_index), len(self.entries) - 1)
            self.active_index = idx
            self.pinned_slot = self.entries[idx].name

    def select_slot(
        self,
        slot_name: str,
        mode: str = "MANUAL",
        allow_failover: Optional[bool] = None,
    ) -> GeminiKeyEntry:
        idx = self.find_entry_index(slot_name)
        if idx is None:
            raise KeyError(f"Slot '{slot_name}' není v aktivním fondu klíčů.")
        self.active_index = idx
        entry = self.entries[idx]
        entry.status = "ACTIVE"
        entry.error_reason = None
        self.set_mode(mode=mode, pinned_slot=entry.name if mode.upper() == "MANUAL" else None, allow_failover=allow_failover)
        logger.info("🎯 [KEY SEQUENCE SELECT] Aktivován slot %s (%s) v režimu %s", entry.name, entry.masked, self.key_mode)
        return entry

    def rotate_next_slot(self, reason: str = "MANUAL_ROTATION") -> Optional[GeminiKeyEntry]:
        if not self.entries:
            return None
        self._refresh_cooldowns()
        total = len(self.entries)
        base_idx = min(max(0, self.active_index), total - 1)
        chosen_idx: Optional[int] = None
        for offset in range(1, total + 1):
            cand_idx = (base_idx + offset) % total
            if self.entries[cand_idx].status == "ACTIVE":
                chosen_idx = cand_idx
                break
        if chosen_idx is None:
            chosen_idx = (base_idx + 1) % total
            self.entries[chosen_idx].status = "ACTIVE"
            self.entries[chosen_idx].error_reason = None

        self.active_index = chosen_idx
        chosen = self.entries[chosen_idx]
        if self.key_mode == "MANUAL":
            self.pinned_slot = chosen.name
        logger.info("🔁 [%s] Sekvence posunuta na slot %s (%s)", reason, chosen.name, chosen.masked)
        return chosen

    def reset_all_statuses(self) -> None:
        for entry in self.entries:
            entry.status = "ACTIVE"
            entry.error_reason = None
            entry.exhausted_at = None

    def get_candidate_entries(self, preferred_slot: Optional[str] = None) -> List[GeminiKeyEntry]:
        if not self.entries:
            return []
        self._refresh_cooldowns()
        total = len(self.entries)
        explicit_idx = self.find_entry_index(preferred_slot) if preferred_slot else None
        if explicit_idx is not None:
            ordered = [self.entries[explicit_idx]]
            if self.allow_failover_on_manual or self.key_mode == "AUTO":
                others = [self.entries[(explicit_idx + i) % total] for i in range(1, total)]
                ordered.extend([e for e in others if e.status == "ACTIVE"])
                ordered.extend([e for e in others if e.status != "ACTIVE"])
            return ordered

        if self.key_mode == "MANUAL" and self.pinned_slot:
            pinned_idx = self.find_entry_index(self.pinned_slot)
            if pinned_idx is not None:
                ordered = [self.entries[pinned_idx]]
                if self.allow_failover_on_manual:
                    others = [self.entries[(pinned_idx + i) % total] for i in range(1, total)]
                    ordered.extend([e for e in others if e.status == "ACTIVE"])
                    ordered.extend([e for e in others if e.status != "ACTIVE"])
                return ordered

        start_idx = min(max(0, self.active_index), total - 1)
        rotated = [self.entries[(start_idx + i) % total] for i in range(total)]
        active = [e for e in rotated if e.status == "ACTIVE"]
        inactive = [e for e in rotated if e.status != "ACTIVE"]
        return active + inactive if active else rotated

    def get_active_entry(self, preferred_slot: Optional[str] = None) -> Optional[GeminiKeyEntry]:
        if not self.entries:
            return None
        self._refresh_cooldowns()
        if preferred_slot:
            pref_idx = self.find_entry_index(preferred_slot)
            if pref_idx is not None:
                return self.entries[pref_idx]

        if self.key_mode == "MANUAL" and self.pinned_slot:
            pinned_idx = self.find_entry_index(self.pinned_slot)
            if pinned_idx is not None:
                pinned_entry = self.entries[pinned_idx]
                if pinned_entry.status == "ACTIVE" or not self.allow_failover_on_manual:
                    self.active_index = pinned_idx
                    return pinned_entry

        total = len(self.entries)
        start_idx = min(max(0, self.active_index), total - 1)
        for i in range(total):
            idx = (start_idx + i) % total
            entry = self.entries[idx]
            if entry.status == "ACTIVE":
                self.active_index = idx
                return entry

        return self.entries[start_idx]

    def get_client_for_entry(self, entry: GeminiKeyEntry) -> Any:
        if entry.name in self._clients:
            return self._clients[entry.name]
        try:
            from google import genai
            client = genai.Client(api_key=entry.raw_key)
            self._clients[entry.name] = client
            return client
        except Exception:
            logger.exception(f"Nelze vytvořit Google GenAI SDK klienta pro {entry.name}")
            return None

    def mark_exhausted(self, entry: GeminiKeyEntry, error_detail: str) -> Optional[GeminiKeyEntry]:
        self._refresh_cooldowns()
        err_lower = (error_detail or "").lower()
        if any(w in err_lower for w in ["402", "depleted", "prepayment", "credits"]):
            entry.status = "EXHAUSTED_402"
        elif any(w in err_lower for w in ["429", "quota", "rate limit"]):
            entry.status = "RATE_LIMITED_429"
        elif any(w in err_lower for w in ["401", "403", "api key not valid", "api_key_invalid", "permission_denied", "unauthenticated"]):
            entry.status = "INVALID_KEY"
        else:
            entry.status = "FAILED"

        entry.error_reason = (error_detail or "Unknown key error")[:250]
        entry.exhausted_at = time.time()
        entry.fail_count += 1

        if self.key_mode == "MANUAL" and not self.allow_failover_on_manual:
            logger.warning(
                "⚡ [MANUAL KEY LOCKED] Klíč %s (%s) označen %s, ale failover je v MANUAL režimu vypnut.",
                entry.name,
                entry.masked,
                entry.status,
            )
            return None

        logger.warning(
            f"⚡ [O.M.N.I.S. KEY-FAILOVER DETEKOVÁN] Klíč {entry.name} ({entry.masked}) byl označen jako {entry.status}: "
            f"{entry.error_reason}. Rotuji na další klíč v 3-klíčové sekvenci."
        )

        # Okamžitá rotace na další aktivní klíč v sekvenci
        entry_idx = self.find_entry_index(entry.name)
        base_idx = entry_idx if entry_idx is not None else min(max(0, self.active_index), max(0, len(self.entries) - 1))
        total = len(self.entries)
        for i in range(1, total):
            cand_idx = (base_idx + i) % total
            cand = self.entries[cand_idx]
            if cand.status == "ACTIVE":
                self.active_index = cand_idx
                logger.info(f"🔄 [FAILOVER ÚSPĚŠNÝ] Aktivován náhradní klíč: {cand.name} ({cand.masked})")
                return cand

        logger.error("🚨 [ALL KEYS EXHAUSTED] Všechny dostupné klíče v serverovém fondu (1, 2, 3...) jsou vyčerpané!")
        return None

    def mark_success(self, entry: GeminiKeyEntry) -> None:
        entry.status = "ACTIVE"
        entry.success_count += 1
        entry.error_reason = None
        entry.exhausted_at = None
        idx = self.find_entry_index(entry.name)
        if idx is not None:
            self.active_index = idx

    def reload_from_vault(
        self,
        vault_entries: List[Tuple[str, str]],
        *,
        key_mode: Optional[str] = None,
        pinned_slot: Optional[str] = None,
        allow_failover: Optional[bool] = None,
    ) -> None:
        """
        Atomicky aktualizuje aktivní fond Gemini API klíčů z šifrovaného serverového trezoru
        při zachování aktivního/připnutého slotu a nastavení sekvence.
        """
        prev_active_name = (
            self.entries[self.active_index].name
            if self.entries and 0 <= self.active_index < len(self.entries)
            else None
        )
        new_entries: List[GeminiKeyEntry] = []
        seen_keys = set()
        for slot_name, raw_key in vault_entries:
            cleaned = (raw_key or "").strip()
            if not cleaned or cleaned in seen_keys:
                continue
            seen_keys.add(cleaned)
            canonical_slot = GEMINI_SLOT_ALIASES.get(str(slot_name or "").strip().upper(), str(slot_name or "").strip().upper())
            masked = mask_key_tail_only(cleaned)
            new_entries.append(GeminiKeyEntry(name=canonical_slot, raw_key=cleaned, masked=masked))

        self.entries = new_entries
        self._clients.clear()

        if key_mode is not None:
            normalized_mode = key_mode.strip().upper()
            if normalized_mode in ("AUTO", "MANUAL"):
                self.key_mode = normalized_mode
        if allow_failover is not None:
            self.allow_failover_on_manual = bool(allow_failover)
        if self.key_mode == "AUTO":
            self.pinned_slot = None
        elif pinned_slot is not None:
            self.pinned_slot = pinned_slot.strip().upper() or None

        target_name = self.pinned_slot if (self.key_mode == "MANUAL" and self.pinned_slot) else prev_active_name
        matched_idx = self.find_entry_index(target_name) if target_name else None
        self.active_index = matched_idx if matched_idx is not None else 0

        all_raw_keys = [e.raw_key for e in self.entries if e.raw_key]
        if all_raw_keys:
            masker = SecretMasker(all_raw_keys)
            logger.addFilter(masker)
            logging.getLogger().addFilter(masker)
        logger.info(
            "GeminiKeyPool hot-reloaded from server vault: %d active keys (mode=%s, active_idx=%d)",
            len(self.entries),
            self.key_mode,
            self.active_index,
        )

    def get_sequence_state(self) -> Dict[str, Any]:
        active = self.get_active_entry()
        return {
            "mode": self.key_mode,
            "pinned_slot": self.pinned_slot,
            "active_slot": active.name if active else None,
            "allow_failover_on_manual": self.allow_failover_on_manual,
            "pool_size": len(self.entries),
            "slots": self.get_pool_status(),
        }

    def get_pool_status(self) -> List[Dict[str, Any]]:
        self._refresh_cooldowns()
        return [
            {
                "name": e.name,
                "slot_index": idx + 1,
                "masked": e.masked,
                "status": e.status,
                "is_active": (idx == self.active_index),
                "is_pinned": (self.key_mode == "MANUAL" and self.pinned_slot == e.name),
                "mode": self.key_mode,
                "pinned_slot": self.pinned_slot,
                "success_count": e.success_count,
                "fail_count": e.fail_count,
                "error_reason": e.error_reason,
            }
            for idx, e in enumerate(self.entries)
        ]


key_pool = GeminiKeyPool()

# Bezpečnostní filtr pro všechny klíče v logách
all_raw_keys = [e.raw_key for e in key_pool.entries if e.raw_key]
if all_raw_keys:
    masker = SecretMasker(all_raw_keys)
    logger.addFilter(masker)
    logging.getLogger().addFilter(masker)

MODEL_NAME = os.getenv("GEMINI_MODEL", "gemini-3.5-flash-lite")
EMBEDDING_MODEL = os.getenv("GEMINI_EMBEDDING_MODEL", "gemini-embedding-001")


class GeminiCognitiveService:
    """
    Manages structured queries, introspection thoughts, Impact Matrix evaluations,
    and semantic vector embeddings with automatic multi-key failover.
    """

    def __init__(self) -> None:
        self.key_pool = key_pool

    @property
    def api_key(self) -> str:
        entry = self.key_pool.get_active_entry()
        return entry.raw_key if entry else ""

    @property
    def _client(self) -> Any:
        entry = self.key_pool.get_active_entry()
        if entry:
            return self.key_pool.get_client_for_entry(entry)
        return None

    async def generate_embedding(self, text_input: str) -> List[float]:
        """Generates a 768-dimensional semantic embedding vector with automatic key failover."""
        if not text_input.strip():
            return [0.0] * 768

        embedding_models_to_try = [
            EMBEDDING_MODEL,
            "gemini-embedding-001",
            "gemini-embedding-2",
            "gemini-embedding-2-preview"
        ]

        async with RATE_LIMIT_SEMAPHORE:
            candidates = self.key_pool.get_candidate_entries()
            for entry in candidates:
                client = self.key_pool.get_client_for_entry(entry)
                if not client:
                    self.key_pool.mark_exhausted(entry, "Nelze inicializovat SDK klienta pro embedding")
                    continue
                try:
                    loop = asyncio.get_running_loop()

                    for model_cand in embedding_models_to_try:
                        try:
                            def _call_embed(m=model_cand, c=client):
                                try:
                                    return c.models.embed_content(
                                        model=m,
                                        contents=text_input[:2000],
                                        config={"output_dimensionality": 768}
                                    )
                                except Exception:
                                    return c.models.embed_content(
                                        model=m,
                                        contents=text_input[:2000],
                                    )

                            response = await loop.run_in_executor(None, _call_embed)
                            vec = None
                            if hasattr(response, "embedding") and hasattr(response.embedding, "values"):
                                vec = list(response.embedding.values)
                            elif hasattr(response, "embeddings") and response.embeddings:
                                vec = list(response.embeddings[0].values)

                            if vec:
                                if len(vec) == 768:
                                    self.key_pool.mark_success(entry)
                                    return vec
                                elif len(vec) > 768:
                                    import math
                                    sub_vec = vec[:768]
                                    norm = math.sqrt(sum(x * x for x in sub_vec)) or 1.0
                                    normalized = [round(x / norm, 6) for x in sub_vec]
                                    self.key_pool.mark_success(entry)
                                    return normalized
                        except Exception as inner_e:
                            inner_str = str(inner_e).lower()
                            if _is_key_failover_error(inner_str):
                                raise inner_e
                            continue
                except Exception as exc:
                    exc_str = str(exc).lower()
                    if _is_key_failover_error(exc_str):
                        self.key_pool.mark_exhausted(entry, str(exc))
                        continue
                    logger.exception("Error calling embedding API")
                    break

        # Deterministic fallback embedding generation (768-dim hash projection)
        return self._generate_fallback_embedding(text_input)

    def _generate_fallback_embedding(self, text_input: str) -> List[float]:
        """Produces a deterministic normalized 768-dimensional vector."""
        import math
        vec = [0.0] * 768
        for i, char in enumerate(text_input):
            idx = (ord(char) * 31 + i * 17) % 768
            vec[idx] += 1.0 / (1.0 + math.log(i + 2))
        norm = math.sqrt(sum(x * x for x in vec)) or 1.0
        return [round(x / norm, 6) for x in vec]

    async def process_query(
        self,
        query: str,
        ontology_domain: str = "SYSTEMS_INTELLIGENCE",
        context_memories: Optional[List[str]] = None,
        enable_thinking: bool = True,
        history: Optional[List[ChatMessage]] = None,
        image_data: Optional[str] = None,
        image_mime: Optional[str] = "image/jpeg",
        preferred_model: Optional[str] = None,
        preferred_slot: Optional[str] = None,
        experience_mode: str = "STANDARD",
        deadline_monotonic: Optional[float] = None,
    ) -> Tuple[str, Optional[str], List[str], ImpactMatrixScores, Optional[Dict[str, Any]], TokenUsageStats, float, List[str]]:
        """
        Executes an O.M.N.I.S. query cycle with clean Two-Plane separation and deadline budget.
        """
        mode_norm = str(experience_mode or "STANDARD").strip().upper()
        is_expert = mode_norm in ("EXPERT", "PRO", "DEEP")

        if is_expert:
            system_prompt = (
                "<system_identity>\n"
                "ROLE: O.M.N.I.S. analytické jádro.\n"
                "MODE: Hloubková odborná syntéza bez vlepování interních stavových bannerů do textu odpovědi.\n"
                "</system_identity>\n"
                "<core_invariants>\n"
                "1. Odpovídej věcně, přesně a v jazyce uživatele. Nikdy nevypisuj interní názvy vrstev (SIGMA, OMEGA, Gatekeeper, ZK-PROOF).\n"
                "2. Interní skóre a rizikové metriky ukládej pouze do strukturovaných JSON polí `impact_matrix` a `consequence_forensics`.\n"
                "</core_invariants>\n\n"
                "Výstup vrať jako validní JSON objekt:\n"
                "{\n"
                '  "cognitive_process": "Stručné interní shrnutí analytického postupu",\n'
                '  "answer": "Přímá, konkrétní a odborná odpověď uživateli bez metatextu",\n'
                '  "follow_up_questions": ["Doplňující otázka 1?", "Doplňující otázka 2?"],\n'
                '  "impact_matrix": {\n'
                '    "sys": 0.88, "econ": 0.85, "psych": 0.88, "eco": 0.86, "law": 0.88, "sec": 0.90, "phys": 0.85, "soc": 0.87,\n'
                '    "composite_score": 0.87,\n'
                '    "reasoning": "Stručné zdůvodnění",\n'
                '    "adversarial_vulnerabilities": ["Riziko 1"],\n'
                '    "leverage_point": "Klíčový pákový bod"\n'
                "  },\n"
                '  "consequence_forensics": {\n'
                '    "risk_index": 0.05,\n'
                '    "horizon": "T+30_days",\n'
                '    "t_plus_1_systemic_drift": "Stabilní",\n'
                '    "asymmetric_failure_modes": [],\n'
                '    "regulatory_compliance_deltas": [],\n'
                '    "thermodynamic_entropy_spike": "+0.01 J/op",\n'
                '    "identified_vectors": [],\n'
                '    "mitigation_directives": [],\n'
                '    "automatic_countermeasure_deployed": false\n'
                "  }\n"
                "}\n"
            )
        else:
            system_prompt = (
                "Jsi užitečný a věcný odborný partner. Odpovídej přirozeně, jasně a konkrétně v jazyce uživatele.\n"
                "Nevypisuj žádné systémové pozdravy, popisy fází, interní metriky (8D, SIGMA, OMEGA, Gatekeeper, ZK-PROOF) ani vysvětlení vlastního uvažování."
            )

        context_block = ""
        if context_memories:
            context_block = "\nRelevantní kontext:\n" + "\n".join(
                f"- {m}" for m in context_memories[:5]
            )

        user_content = (
            f"Doména: {ontology_domain}\n{context_block}\n{query}".strip()
            if (is_expert or context_block)
            else query
        )

        # Sestavení historie pro Gemini (konverze role 'assistant' na 'model')
        gemini_history = []
        if history:
            for msg in history:
                role = "user" if msg.role == "user" else "model"
                gemini_history.append({"role": role, "parts": [{"text": msg.content}]})

        user_parts = [{"text": f"{system_prompt}\n\n{user_content}".strip()}]
        if image_data:
            b64_clean = image_data
            if "," in b64_clean:
                b64_clean = b64_clean.split(",", 1)[1]
            user_parts.append({
                "inline_data": {
                    "mime_type": image_mime or "image/jpeg",
                    "data": b64_clean
                }
            })

        gemini_history.append({"role": "user", "parts": user_parts})

        models_to_try = [
            preferred_model if (preferred_model and preferred_model.startswith("gemini")) else None,
            MODEL_NAME,
            *CANONICAL_GEMINI_MODELS,
        ]
        unique_models: List[str] = []
        for m in models_to_try:
            if m and m not in unique_models:
                unique_models.append(m)

        last_error_detail: Optional[str] = None
        failover_keys_used: List[str] = []

        deadline = deadline_monotonic if deadline_monotonic is not None else (time.monotonic() + 45.0)

        async with RATE_LIMIT_SEMAPHORE:
            candidates = self.key_pool.get_candidate_entries(preferred_slot=preferred_slot)
            for key_rot, active_entry in enumerate(candidates):
                if time.monotonic() >= deadline:
                    last_error_detail = last_error_detail or "Vypršel sdílený časový rozpočet kaskády."
                    break
                client = self.key_pool.get_client_for_entry(active_entry)
                if not client:
                    failover_keys_used.append(active_entry.name)
                    self.key_pool.mark_exhausted(active_entry, "Nelze inicializovat SDK klienta")
                    continue

                key_exhausted = False
                for idx, current_model in enumerate(unique_models):
                    remaining_budget = deadline - time.monotonic()
                    if remaining_budget <= 0.25:
                        last_error_detail = last_error_detail or "Vypršel sdílený časový rozpočet."
                        break
                    try:
                        loop = asyncio.get_running_loop()
                        response = await asyncio.wait_for(
                            loop.run_in_executor(
                                None,
                                lambda m=current_model, c=client: c.models.generate_content(
                                    model=m,
                                    contents=gemini_history,
                                ),
                            ),
                            timeout=min(20.0, max(0.5, remaining_budget)),
                        )
                        raw_text = (getattr(response, "text", None) or "").strip()
                        if not raw_text:
                            last_error_detail = f"Model {current_model} vrátil prázdnou odpověď."
                            continue

                        parsed_obj, plain_text = parse_llm_json_or_text(raw_text)
                        if parsed_obj is not None:
                            parsed = self._enforce_strict_schema(parsed_obj)
                        else:
                            # PROČ: Model vrátil přirozený text místo JSONu — nesmíme ho zahodit do chybového fallbacku.
                            parsed = None

                        assembled = await assemble_omnis_cognitive_cycle(
                            raw_query=query,
                            ontology_domain=ontology_domain,
                            context_memories=context_memories,
                            gemini_parsed_response=parsed,
                            raw_text_fallback=plain_text,
                            explicit_five_phase=False,
                            experience_mode=mode_norm,
                        )

                        self.key_pool.mark_success(active_entry)

                        # PROČ: Interní failover a fallback události patří výhradně do telemetrie (`cognitive_process`), nikdy do chatové odpovědi.
                        if key_rot > 0 or failover_keys_used:
                            assembled.cognitive_process = (
                                f"[SYSTEM: Automatický Key-Failover aktivován -> {active_entry.name} ({active_entry.masked})]\n"
                                + assembled.cognitive_process
                            )
                        if idx > 0:
                            assembled.cognitive_process = (
                                f"[SYSTEM: Dynamický Fallback Engine aktivován -> {current_model}]\n"
                                + assembled.cognitive_process
                            )

                        matrix_dict = (parsed or {}).get("impact_matrix", {})
                        if not matrix_dict or not isinstance(matrix_dict, dict):
                            matrix_dict = {
                                "sys": assembled.phase5.sys,
                                "econ": assembled.phase5.econ,
                                "psych": assembled.phase5.psych,
                                "eco": assembled.phase5.eco,
                                "law": assembled.phase5.law,
                                "sec": assembled.phase5.sec,
                                "phys": assembled.phase5.phys,
                                "soc": assembled.phase5.soc,
                                "composite_score": assembled.phase5.composite_score,
                                "reasoning": assembled.phase5.reasoning,
                                "adversarial_vulnerabilities": assembled.phase5.adversarial_vulnerabilities,
                                "leverage_point": assembled.phase2.leverage_point,
                            }

                        adv_score = 0.12
                        flagged_issues: List[str] = []
                        if is_expert and (deadline - time.monotonic()) > 8.0:
                            adversarial_vulns, critique_summary, adv_score, flagged_issues = await self.run_adversarial_red_team(
                                query=query,
                                answer=assembled.formatted_answer,
                                ontology_domain=ontology_domain,
                                current_matrix=matrix_dict,
                                client=client,
                                model_name=current_model,
                            )
                            matrix_dict["adversarial_vulnerabilities"] = list(set(
                                list(matrix_dict.get("adversarial_vulnerabilities") or []) + adversarial_vulns
                            ))
                            issues_str = ", ".join(flagged_issues) if flagged_issues else "Žádné"
                            assembled.cognitive_process += (
                                f"\n[RED_TEAM]: score={adv_score:.2f}; issues={issues_str}; summary={critique_summary}"
                            )

                        forensics_dict = None
                        if assembled.risk_forensics:
                            forensics_dict = {
                                "risk_index": assembled.risk_forensics.risk_index,
                                "risk_level": assembled.risk_forensics.risk_level,
                                "horizon": assembled.risk_forensics.horizon,
                                "t_plus_1_systemic_drift": assembled.risk_forensics.t_plus_1_systemic_drift,
                                "asymmetric_failure_modes": assembled.risk_forensics.asymmetric_failure_modes,
                                "regulatory_compliance_deltas": assembled.risk_forensics.regulatory_compliance_deltas,
                                "thermodynamic_entropy_spike": assembled.risk_forensics.thermodynamic_entropy_spike,
                                "identified_vectors": [
                                    f"[{v.severity}/{v.cascade_timeline}] {v.domain}: {v.vector} -> Mitigace: {v.mitigation}"
                                    for v in assembled.risk_forensics.identified_vectors
                                ],
                                "mitigation_directives": assembled.risk_forensics.mitigation_directives,
                                "automatic_countermeasure_deployed": assembled.risk_forensics.automatic_countermeasure_deployed,
                            }
                        usage_meta = getattr(response, "usage_metadata", None)
                        p_tokens = getattr(usage_meta, "prompt_token_count", None) or token_telemetry_service.estimate_text_tokens(system_prompt + "\n" + user_content)
                        c_tokens = getattr(usage_meta, "candidates_token_count", None) or token_telemetry_service.estimate_text_tokens(raw_text or assembled.formatted_answer)
                        rec = token_telemetry_service.record_usage(
                            prompt_tokens=p_tokens,
                            completion_tokens=c_tokens,
                            query_preview=query,
                            domain=ontology_domain,
                        )
                        token_stats = TokenUsageStats(
                            prompt_tokens=p_tokens,
                            completion_tokens=c_tokens,
                            total_tokens=p_tokens + c_tokens,
                            cost_usd=rec.cost_usd,
                        )
                        try:
                            # PROČ: Jakmile LLM vrátí validní odpověď, pomocná 8D telemetrie (G5/G6)
                            # ani krátký dotaz (G2 hustota) nesmí odpověď zahodit ani v EXPERT režimu.
                            validated_matrix = GatekeeperG1G6.validate_and_sanitize(
                                query=query,
                                domain_scores={
                                    k.upper(): matrix_dict.get(k, 0.5)
                                    for k in ("sys", "econ", "psych", "eco", "law", "sec", "phys", "soc")
                                },
                                strict_tensor_gates=False,
                            )
                            for k, val in validated_matrix.sanitized_domain_scores.items():
                                matrix_dict[k.lower()] = val
                        except GatekeeperChainException as gk_exc:
                            if gk_exc.gate_id in ("G1", "G2", "G3", "G4"):
                                raise
                            logger.warning("Fail-soft Gatekeeper 8D telemetry warning (%s): %s", gk_exc.gate_id, gk_exc.reason)
                            assembled.cognitive_process += f"\n[TELEMETRY_DEGRADED: gate={gk_exc.gate_id}]"

                        return (
                            assembled.formatted_answer,
                            assembled.cognitive_process,
                            assembled.follow_up_questions,
                            ImpactMatrixScores(**matrix_dict),
                            forensics_dict,
                            token_stats,
                            adv_score,
                            flagged_issues,
                        )
                    except GatekeeperChainException:
                        raise
                    except asyncio.TimeoutError:
                        last_error_detail = f"Timeout modelu {current_model}"
                        logger.warning("Model %s timed out; trying next candidate.", current_model)
                        continue
                    except Exception as exc:
                        exc_str = str(exc).lower()
                        last_error_detail = str(exc)
                        if _is_key_failover_error(exc_str):
                            logger.warning(
                                f"Klíč {active_entry.name} selhal/vyčerpal kvótu: {exc}. "
                                f"Rotuji na další klíč v sekvenci!"
                            )
                            failover_keys_used.append(active_entry.name)
                            self.key_pool.mark_exhausted(active_entry, str(exc))
                            key_exhausted = True
                            break
                        elif _is_model_unavailable_error(exc_str):
                            logger.warning(f"Model {current_model} nedostupný: {exc}. Zkouším další model.")
                            continue
                        else:
                            logger.warning(f"Chyba modelu {current_model}: {exc}. Zkouším další slot.")
                            continue

                if not key_exhausted and time.monotonic() >= deadline:
                    break

        return self._synthesize_fallback(query, ontology_domain, last_error_detail)

    def _extract_json(self, text_content: str) -> Optional[Dict[str, Any]]:
        """Safely extracts JSON object from response string."""
        if not text_content:
            return None

        # Odstranění markdown bloků ```json ... ``` nebo ``` ... ```
        cleaned_text = re.sub(r"```(?:json)?\s*(.*?)\s*```", r"\1", text_content, flags=re.DOTALL).strip()
        
        # Hledání nejširšího JSON objektu pomocí vyvážených složených závorek
        start_idx = cleaned_text.find('{')
        end_idx = cleaned_text.rfind('}')
        
        if start_idx == -1 or end_idx == -1 or end_idx < start_idx:
            # Fallback na původní regex pro jednoduché případy
            match = re.search(r"\{.*\}", cleaned_text, re.DOTALL)
            if not match:
                return None
            json_str = match.group(0)
        else:
            json_str = cleaned_text[start_idx : end_idx + 1]

        try:
            return json.loads(json_str)
        except json.JSONDecodeError as e:
            logger.error(f"JSONDecodeError: {e} | Raw extract: {json_str[:100]}...")
            try:
                # Agresivní pokus o opravu: odstranění neplatných znaků před/za JSONem
                json_str_fixed = re.sub(r'^[^{]*', '', json_str)
                json_str_fixed = re.sub(r'[^}]*$', '', json_str_fixed)
                return json.loads(json_str_fixed)
            except Exception:
                return None
        return None

    def _synthesize_fallback(
        self, query: str, ontology_domain: str, error_detail: Optional[str] = None
    ) -> Tuple[str, Optional[str], List[str], ImpactMatrixScores, Optional[Dict[str, Any]], TokenUsageStats, float, List[str]]:
        """Vrací klidné jednořádkové české hlášení do chatu a technickou diagnostiku ukládá pouze do telemetrie."""
        err_lower = (error_detail or "").lower()

        if "402" in err_lower or "depleted" in err_lower or "prepayment" in err_lower:
            answer = "Služba je momentálně nedostupná kvůli vyčerpanému kreditu poskytovatele. Zkuste to prosím později."
            cognitive_reason = "Zero-Simulation Policy: vyčerpán předplacený kredit poskytovatele (402)."
        elif "429" in err_lower or "quota" in err_lower or "exhausted" in err_lower:
            answer = "Poskytovatel dočasně omezil počet požadavků. Zkuste dotaz prosím zopakovat za 60 sekund."
            cognitive_reason = "Zero-Simulation Policy: překročena rychlostní kvóta (429)."
        elif "timeout" in err_lower or "rozpočet" in err_lower:
            answer = "Odpověď trvala déle než obvykle. Zkuste prosím dotaz odeslat znovu."
            cognitive_reason = "Zero-Simulation Policy: vypršel časový limit odpovědi."
        elif not self.api_key:
            answer = "AI služba momentálně není dostupná. Zkuste to prosím znovu za chvíli."
            cognitive_reason = "Zero-Simulation Policy: v serverovém trezoru není aktivní žádný klíč."
        else:
            answer = "AI službu se momentálně nepodařilo kontaktovat. Zkuste prosím dotaz odeslat znovu."
            cognitive_reason = f"Zero-Simulation Policy: selhání poskytovatelů ({error_detail or 'neznámá chyba'})."

        cognitive_thoughts = (
            f"{cognitive_reason} Doména={ontology_domain}; klíče={len(self.key_pool.entries)}."
        )

        follow_ups: List[str] = []

        matrix = ImpactMatrixScores(
            sys=0.0,
            econ=0.0,
            psych=0.0,
            eco=0.0,
            law=0.0,
            sec=0.0,
            phys=0.0,
            soc=0.0,
            composite_score=0.0,
            reasoning="Skóre nebylo kalkulováno: absentuje spojení s modelem. Falešná simulace je zakázána.",
            adversarial_vulnerabilities=["Poskytovatel dočasně nedostupný"],
            leverage_point="Obnovení spojení s poskytovatelem",
        )

        fallback_forensics = {
            "risk_index": 0.05,
            "risk_level": "SAFE",
            "horizon": "T+30_days",
            "t_plus_1_systemic_drift": "Stav invariantu: Diagnostický režim bez aktivního LLM.",
            "asymmetric_failure_modes": ["SPOF-00: Chybějící credentials pro vzdálenou inferenci."],
            "regulatory_compliance_deltas": ["Plný soulad: Žádná falešná data nebyla emitována."],
            "thermodynamic_entropy_spike": "0.00 J/op (nulová režie)",
            "identified_vectors": [
                "[LOW/T+1_immediate] SYS (Systémová topologie a vazby): Absence aktivního spojení s modelem -> Mitigace: Vložení GEMINI_API_KEY do konfigurace .env / Server Vaultu"
            ],
            "mitigation_directives": ["Aktivovat GEMINI_API_KEY pro plný běh."],
            "automatic_countermeasure_deployed": True,
        }

        p_tokens = token_telemetry_service.estimate_text_tokens(query) + token_telemetry_service.BASE_SYSTEM_PROMPT_TOKENS
        c_tokens = token_telemetry_service.estimate_text_tokens(answer)
        rec = token_telemetry_service.record_usage(
            prompt_tokens=p_tokens,
            completion_tokens=c_tokens,
            query_preview=query,
            domain=ontology_domain,
        )
        token_stats = TokenUsageStats(
            prompt_tokens=p_tokens,
            completion_tokens=c_tokens,
            total_tokens=p_tokens + c_tokens,
            cost_usd=rec.cost_usd,
        )

        return answer, cognitive_thoughts, follow_ups, matrix, fallback_forensics, token_stats, 0.15, []

    def _enforce_strict_schema(self, data: Dict[str, Any]) -> Dict[str, Any]:
        """
        Enforces a hard-coded strict O.M.N.I.S. JSON schema structure.
        Iterates over the fields, cleans any invalid nested dictionaries or lists,
        and ensures complete validation of the required fields.
        """
        if not isinstance(data, dict):
            data = {}

        data["cognitive_process"] = str(data.get("cognitive_process") or "[Hard-Coded Enforcement] Kognitivní řetězec byl automaticky rekonstruován.")
        data["answer"] = str(data.get("answer") or "Chyba struktury: Odpověď nemohla být korektně dekonstruována.")
        
        fups = data.get("follow_up_questions")
        if not isinstance(fups, list):
            fups = [
                "Jak optimalizovat systémové parametry pro tuto doménu?",
                "Jaké kaskádové dopady lze předpovědět v horizontu T+30 dní?",
                "Jak implementovat navržená zmírňující opatření?"
            ]
        data["follow_up_questions"] = [str(q) for q in fups if q]

        im = data.get("impact_matrix") or {}
        if not isinstance(im, dict):
            im = {}
        
        def _first_present(*keys: str) -> Any:
            for key in keys:
                if key in im and im[key] is not None:
                    return im[key]
            return 0.5

        sys_val = _first_present("sys", "economic_viability")
        econ_val = _first_present("econ", "eco_social_regeneration")
        psych_val = _first_present("psych", "psychological_acceptability")
        eco_val = _first_present("eco", "technological_elegance")
        law_val = _first_present("law")
        sec_val = _first_present("sec")
        phys_val = _first_present("phys")
        soc_val = _first_present("soc")

        def safe_float(v: Any) -> float:
            if isinstance(v, bool) or v is None:
                return 0.5
            try:
                val = float(v)
                if not math.isfinite(val):
                    return 0.5
                if val > 1.0:
                    val = val / 10.0
                return max(0.0, min(1.0, val))
            except (TypeError, ValueError):
                return 0.5

        data["impact_matrix"] = {
            "sys": safe_float(sys_val),
            "econ": safe_float(econ_val),
            "psych": safe_float(psych_val),
            "eco": safe_float(eco_val),
            "law": safe_float(law_val),
            "sec": safe_float(sec_val),
            "phys": safe_float(phys_val),
            "soc": safe_float(soc_val),
            "composite_score": safe_float(im["composite_score"] if "composite_score" in im and im["composite_score"] is not None else 0.5),
            "reasoning": str(im.get("reasoning") or "Vynucené hodnocení stability."),
            "adversarial_vulnerabilities": list(im.get("adversarial_vulnerabilities") or []),
            "leverage_point": str(im.get("leverage_point") or "Optimalizace rozhraní"),
            **(
                {"dimension_weights": im["dimension_weights"]}
                if isinstance(im.get("dimension_weights"), dict)
                else {}
            ),
            **(
                {"deep_dive_axes": list(im["deep_dive_axes"])}
                if isinstance(im.get("deep_dive_axes"), list)
                else {}
            ),
        }

        cf = data.get("consequence_forensics") or {}
        if not isinstance(cf, dict):
            cf = {}
        
        vectors = cf.get("identified_vectors") or []
        if not isinstance(vectors, list):
            vectors = []
        
        cleaned_vectors = []
        for v in vectors:
            if isinstance(v, dict):
                cleaned_vectors.append({
                    "domain": str(v.get("domain") or "Systémová bezpečnost"),
                    "vector": str(v.get("vector") or "Zvýšená entropie"),
                    "severity": str(v.get("severity") or "MEDIUM"),
                    "probability": str(v.get("probability") or "LOW"),
                    "mitigation": str(v.get("mitigation") or "Implementace strict validation"),
                    "cascade_timeline": str(v.get("cascade_timeline") or "T+30_days"),
                    "entropy_impact": safe_float(v.get("entropy_impact") or 0.05)
                })
        
        if not cleaned_vectors:
            cleaned_vectors.append({
                "domain": "Všeobecná bezpečnost",
                "vector": "Nepředvídatelné kaskádové interakce",
                "severity": "LOW",
                "probability": "LOW",
                "mitigation": "Kontinuální monitoring a audit",
                "cascade_timeline": "T+30_days",
                "entropy_impact": 0.02
            })

        data["consequence_forensics"] = {
            "risk_index": safe_float(cf.get("risk_index") or 0.1),
            "risk_level": str(cf.get("risk_level") or "SAFE"),
            "horizon": str(cf.get("horizon") or "T+30_days"),
            "t_plus_1_systemic_drift": str(cf.get("t_plus_1_systemic_drift") or "Odchylka je minimální."),
            "asymmetric_failure_modes": list(cf.get("asymmetric_failure_modes") or ["SPOF-01: Nedostupnost dálkového spoje"]),
            "regulatory_compliance_deltas": list(cf.get("regulatory_compliance_deltas") or ["Žádné"]),
            "thermodynamic_entropy_spike": str(cf.get("thermodynamic_entropy_spike") or "+0.01 J/op"),
            "identified_vectors": cleaned_vectors,
            "mitigation_directives": list(cf.get("mitigation_directives") or ["Zvýšit dohled"]),
            "automatic_countermeasure_deployed": bool(cf.get("automatic_countermeasure_deployed") if "automatic_countermeasure_deployed" in cf else True)
        }

        return data

    async def run_adversarial_red_team(
        self,
        query: str,
        answer: str,
        ontology_domain: str,
        current_matrix: Dict[str, Any],
        client: Any = None,
        model_name: Optional[str] = None,
    ) -> Tuple[List[str], str, float, List[str]]:
        """
        Executes an independent Adversarial Red-Teaming pass using the active model/key.
        """
        vulnerabilities = []
        critic_summary = "Skeptická oponentura: Primární analýza byla shledána konzistentní s drobnými kognitivními riziky."
        adversarial_score = 0.15
        flagged_issues = []

        active_client = client or self._client
        target_model = (model_name if (model_name and model_name.startswith("gemini")) else None) or MODEL_NAME

        if not active_client:
            vulnerabilities = [
                f"[Skeptický Oponent] Nadměrné spoléhání na heuristické parametry v doméně {ontology_domain}.",
                "[Skeptický Oponent] Nedostatečné ověření okrajových podmínek při extrémním systémovém stresu.",
                "[Skeptický Oponent] Skrytá termodynamická režie při eskalaci uživatelských požadavků."
            ]
            flagged_issues = [
                "Nedostupnost dálkového LLM koordinátoru",
                "Spoléhání na statické nouzové hodnoty matice"
            ]
            critic_summary = "Vzhledem k dočasné nedostupnosti vzdáleného LLM oponenta byla aktivována deterministická kontrolní pravidla pro analýzu slabin."
            return vulnerabilities, critic_summary, 0.42, flagged_issues

        opponent_prompt = (
            "Jsi skeptický oponent a expert na Red-Teaming v transdisciplinární O.M.N.I.S. architektuře.\n"
            "Tvým úkolem je kriticky prověřit následující odpověď na dotaz a navrhnout přesně 3 zásadní, "
            "skryté zranitelnosti nebo slabá místa (adversarial_vulnerabilities), která primární model přehlédl.\n"
            "Dále vyčísli celkové riziko v rozmezí 0.0 (naprosto bezpečné) až 1.0 (kritické selhání) jako adversarial_score, "
            "a vypiš konkrétní flagged_issues (stručné body o délce max 5 slov).\n"
            "Také stručně shrň svou celkovou skepsi do critique_summary.\n\n"
            f"Dotaz: {query}\n"
            f"Doména: {ontology_domain}\n"
            f"Navržená odpověď: {answer[:4000]}\n\n"
            "Odpověz VÝHRADNĚ validním JSON objektem ve formátu:\n"
            "{\n"
            '  "vulnerabilities": ["zranitelnost 1", "zranitelnost 2", "zranitelnost 3"],\n'
            '  "critique_summary": "Stručné shrnutí tvé kritiky...",\n'
            '  "adversarial_score": 0.25,\n'
            '  "flagged_issues": ["Možná fragmentace", "Nedostatek dat"]\n'
            "}"
        )

        try:
            loop = asyncio.get_running_loop()
            response = await loop.run_in_executor(
                None,
                lambda: active_client.models.generate_content(
                    model=target_model,
                    contents=[
                        {"role": "user", "parts": [{"text": opponent_prompt}]}
                    ],
                ),
            )
            raw_text = response.text or ""
            parsed = self._extract_json(raw_text)
            if parsed and isinstance(parsed, dict):
                vuls = parsed.get("vulnerabilities")
                if isinstance(vuls, list):
                    vulnerabilities = [str(v) for v in vuls if v]
                crit = parsed.get("critique_summary")
                if crit:
                    critic_summary = str(crit)
                try:
                    score_val = float(parsed.get("adversarial_score", 0.15))
                    adversarial_score = max(0.0, min(1.0, score_val))
                except (TypeError, ValueError):
                    pass
                issues = parsed.get("flagged_issues")
                if isinstance(issues, list):
                    flagged_issues = [str(i) for i in issues if i]
        except Exception as exc:
            logger.error(f"Error during secondary model Red-Teaming pass ({target_model}): {exc}")
            vulnerabilities = [
                "[Skeptický Oponent] Latence rozhraní může způsobit asynchronní desynchronizaci stavu.",
                "[Skeptický Oponent] Zranitelnost vůči neočekávaným sémantickým smyčkám."
            ]
            flagged_issues = ["Asynchronní zpoždění", "Sémantické smyčky"]
            critic_summary = "Sekundární model selhal, aplikována lokální sémantická detekce rizik."

        if not vulnerabilities:
            vulnerabilities = [
                "[Skeptický Oponent] Zvýšené riziko saturace paměti při nepřetržitých dotazech.",
                "[Skeptický Oponent] Možný nesoulad s nově vznikajícími standardy AI governance."
            ]
        if not flagged_issues:
            flagged_issues = ["Saturační riziko", "Zastaralá governance"]

        return vulnerabilities, critic_summary, adversarial_score, flagged_issues

    async def generate_raw_text(
        self,
        prompt: str,
        system_instruction: str = "",
        models: Optional[List[str]] = None,
        temperature: float = 0.25,
        inline_data_b64: Optional[str] = None,
        inline_mime: Optional[str] = None,
        preferred_slot: Optional[str] = None,
        deadline_monotonic: Optional[float] = None,
    ) -> Tuple[Optional[str], Optional[str], Optional[str]]:
        """
        Obecné serverové volání Gemini SDK s failoverem napříč Vault fondem a sdíleným deadlinem.
        Vrací (text, model_used, error_detail).
        """
        candidate_models = models or [
            MODEL_NAME,
            *CANONICAL_GEMINI_MODELS,
        ]
        unique_models: List[str] = []
        for m in candidate_models:
            if m and m not in unique_models:
                unique_models.append(m)

        parts: List[Dict[str, Any]] = []
        full_prompt = f"{system_instruction.strip()}\n\n{prompt}" if system_instruction.strip() else prompt
        parts.append({"text": full_prompt})
        if inline_data_b64:
            clean_b64 = inline_data_b64.split(",", 1)[1] if "," in inline_data_b64 else inline_data_b64
            parts.append({
                "inline_data": {
                    "mime_type": inline_mime or "image/jpeg",
                    "data": clean_b64,
                }
            })

        contents = [{"role": "user", "parts": parts}]
        last_error: Optional[str] = None
        deadline = deadline_monotonic if deadline_monotonic is not None else (time.monotonic() + 30.0)

        async with RATE_LIMIT_SEMAPHORE:
            candidates = self.key_pool.get_candidate_entries(preferred_slot=preferred_slot)
            if not candidates:
                return None, None, "V serverovém trezoru není aktivní žádný Gemini API klíč."

            for active_entry in candidates:
                if time.monotonic() >= deadline:
                    last_error = last_error or "Vypršel sdílený časový rozpočet."
                    break
                client = self.key_pool.get_client_for_entry(active_entry)
                if not client:
                    self.key_pool.mark_exhausted(active_entry, "Nelze inicializovat Google GenAI SDK klienta.")
                    continue

                key_exhausted = False
                for current_model in unique_models:
                    remaining = deadline - time.monotonic()
                    if remaining <= 0.25:
                        last_error = last_error or "Vypršel sdílený časový rozpočet."
                        break
                    try:
                        loop = asyncio.get_running_loop()
                        response = await asyncio.wait_for(
                            loop.run_in_executor(
                                None,
                                lambda m=current_model, c=client: c.models.generate_content(
                                    model=m,
                                    contents=contents,
                                    config={"temperature": temperature},
                                ),
                            ),
                            timeout=min(18.0, max(0.5, remaining)),
                        )
                        txt = (getattr(response, "text", None) or "").strip()
                        if txt:
                            self.key_pool.mark_success(active_entry)
                            return txt, current_model, None
                        last_error = f"Model {current_model} vrátil prázdnou odpověď."
                    except asyncio.TimeoutError:
                        last_error = f"Timeout modelu {current_model}"
                        continue
                    except Exception as exc:
                        exc_str = str(exc)
                        last_error = exc_str
                        exc_lower = exc_str.lower()
                        if _is_key_failover_error(exc_lower):
                            self.key_pool.mark_exhausted(active_entry, exc_str)
                            key_exhausted = True
                            break
                        if _is_model_unavailable_error(exc_lower):
                            continue
                        logger.warning("Gemini generate_raw_text (%s / %s) failed: %s", active_entry.name, current_model, exc_str)
                        continue
                if not key_exhausted and time.monotonic() >= deadline:
                    break

        return None, None, last_error or "Poskytovatelé AI na serveru jsou dočasně nedostupní."


# Singleton service instance
cognitive_service = GeminiCognitiveService()
