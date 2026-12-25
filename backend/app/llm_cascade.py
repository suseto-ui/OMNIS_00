"""
O.M.N.I.S. APEX v4.6.0-GA - Unified Asynchronous Multi-Provider LLM Cascade & Circuit Breaker Gateway
Tiers (Server Vault Cloud Cascade):
  1. GroqCloud API (Free tier, ultra-fast Llama 3.3 70B)
  2. Google Gemini API (REST free tier, 3-key sequence)
  3. OpenRouter API (OpenRouter free model router)
"""

from __future__ import annotations

import asyncio
import logging
import os
import random
import re
import threading
import time
import uuid
from dataclasses import dataclass, field
from enum import Enum
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Tuple

try:
    from backend.config import OmnisSettings as _OmnisSettings
except ImportError:  # pragma: no cover - stdlib fallback without pydantic
    class _OmnisSettings:  # type: ignore[no-redef]
        GEMINI_MODEL: str = "gemini-3.5-flash-lite"
        LLM_PROVIDER_MODE: str = "all"

OmnisSettings = _OmnisSettings

try:
    import httpx
except ImportError:  # pragma: no cover
    httpx = None  # type: ignore[assignment]

logger = logging.getLogger("omnis.llm_cascade")

MODEL_SKIP_TTL_SECONDS = 1800.0
DEFAULT_CASCADE_DEADLINE_SECONDS = 45.0
AUTH_SKIP_TTL_SECONDS = 60.0

RETRY_AFTER_BURST_MIN_SECONDS = 5.0
RETRY_AFTER_BURST_MAX_SECONDS = 300.0
DEFAULT_429_RETRY_AFTER_SECONDS = 15.0

DEFAULT_GEMINI_FALLBACK_MODELS: Tuple[str, ...] = (
    "gemini-3.5-flash-lite",
    "gemini-3.8-flash",
)
DEFAULT_GROQ_MODEL = "llama-3.3-70b-versatile"
DEFAULT_OPENROUTER_MODEL = "openrouter/free"


def parse_retry_after_seconds(header_value: Optional[str], default: float = DEFAULT_429_RETRY_AFTER_SECONDS) -> float:
    """Extrahuje Retry-After (v sekundách) a bezpečně jej omezí do BURST okna [5.0, 300.0]."""
    if not header_value:
        return min(RETRY_AFTER_BURST_MAX_SECONDS, max(RETRY_AFTER_BURST_MIN_SECONDS, float(default)))
    try:
        parsed = float(str(header_value).strip())
        if parsed > 0:
            return min(RETRY_AFTER_BURST_MAX_SECONDS, max(RETRY_AFTER_BURST_MIN_SECONDS, parsed))
    except (TypeError, ValueError):
        pass
    return min(RETRY_AFTER_BURST_MAX_SECONDS, max(RETRY_AFTER_BURST_MIN_SECONDS, float(default)))


class CircuitState(str, Enum):
    CLOSED = "CLOSED"
    OPEN = "OPEN"
    HALF_OPEN = "HALF_OPEN"


@dataclass
class ProviderCircuitBreaker:
    """Deterministický lokální Circuit Breaker pro externí LLM poskytovatele a jednotlivé modely.

    POZOR: `threading.RLock` synchronizuje pouze vlákna uvnitř JEDNOHO Gunicorn worker procesu.
    Globální koordinace mezi `--workers 4` vyžaduje PostgreSQL 17 tabulku `public.provider_breaker_state`
    s `pg_notify` / `LISTEN omnis_breaker_updated` (viz `backend/security/rate_limit_guard.py`).
    """

    name: str
    failure_threshold: int = 2
    recovery_timeout_seconds: float = 15.0
    # Musí být striktně vyšší než DEFAULT_CASCADE_DEADLINE_SECONDS (45.0 s), aby se legální probe neuvolnil předčasně.
    half_open_probe_timeout_seconds: float = 60.0
    clock: Callable[[], float] = time.monotonic

    state: CircuitState = CircuitState.CLOSED
    failure_count: int = 0
    opened_at: Optional[float] = None
    cooldown_until: Optional[float] = None
    last_error: Optional[str] = None
    last_status_code: Optional[int] = None
    retry_after_seconds: Optional[float] = None
    half_open_probe_in_flight: bool = False
    half_open_probe_started_at: Optional[float] = None
    _half_open_probe_token: Optional[str] = field(default=None, init=False, repr=False, compare=False)
    events: List[Dict[str, Any]] = field(default_factory=list)
    _lock: threading.RLock = field(default_factory=threading.RLock, init=False, repr=False, compare=False)

    def _append_event(self, event_type: str, detail: str, status_code: Optional[int] = None) -> None:
        entry = {
            "provider": self.name,
            "state": self.state.value,
            "event": event_type,
            "status_code": status_code,
            "detail": detail[:240],
            "cooldown_remaining_seconds": self.cooldown_remaining_seconds(),
        }
        self.events.append(entry)
        if len(self.events) > 20:
            self.events = self.events[-20:]

    def cooldown_remaining_seconds(self) -> float:
        with self._lock:
            if self.state != CircuitState.OPEN:
                return 0.0
            now = self.clock()
            if self.cooldown_until is not None:
                return round(max(0.0, self.cooldown_until - now), 2)
            if self.opened_at is not None:
                return round(max(0.0, (self.opened_at + self.recovery_timeout_seconds) - now), 2)
            return 0.0

    def try_acquire_request(self) -> tuple[bool, Optional[str]]:
        """Atomicky ověří přístup a v režimu HALF_OPEN vrátí unikátní `probe_token` proti ABA race."""
        with self._lock:
            if self.state == CircuitState.CLOSED:
                return True, None
            if self.state == CircuitState.OPEN:
                now = self.clock()
                deadline = self.cooldown_until
                if deadline is None and self.opened_at is not None:
                    deadline = self.opened_at + self.recovery_timeout_seconds
                if deadline is not None and now >= deadline:
                    token = uuid.uuid4().hex
                    self.state = CircuitState.HALF_OPEN
                    self.cooldown_until = None
                    self.half_open_probe_in_flight = True
                    self.half_open_probe_started_at = now
                    self._half_open_probe_token = token
                    self._append_event("HALF_OPEN_PROBE", "Cooldown elapsed; single recovery probe acquired")
                    return True, token
                return False, None
            # HALF_OPEN: atomický single-probe zámek + auto-release při překročení deadline (stale-lock ochrana)
            now = self.clock()
            if self.half_open_probe_in_flight and self.half_open_probe_started_at is not None:
                if (now - self.half_open_probe_started_at) >= self.half_open_probe_timeout_seconds:
                    self.half_open_probe_in_flight = False
                    self.half_open_probe_started_at = None
                    self._half_open_probe_token = None
                    self._append_event("HALF_OPEN_PROBE_EXPIRED", "Stale HALF_OPEN probe lock auto-released after deadline")
            if not self.half_open_probe_in_flight:
                token = uuid.uuid4().hex
                self.half_open_probe_in_flight = True
                self.half_open_probe_started_at = now
                self._half_open_probe_token = token
                self._append_event("HALF_OPEN_PROBE", "Recovery probe lock acquired")
                return True, token
            return False, None

    def allow_request(self) -> bool:
        allowed, _token = self.try_acquire_request()
        return allowed

    def release_probe_lock(self, probe_token: Optional[str] = None) -> bool:
        """Uvolní HALF_OPEN probe zámek VÝHRADNĚ při shodě vlastnického `probe_token` (ochrana proti ABA race)."""
        with self._lock:
            if self.state != CircuitState.HALF_OPEN or not self.half_open_probe_in_flight:
                return False
            if self._half_open_probe_token is not None and probe_token != self._half_open_probe_token:
                return False
            self.half_open_probe_in_flight = False
            self.half_open_probe_started_at = None
            self._half_open_probe_token = None
            return True

    def record_success(self) -> None:
        with self._lock:
            was_degraded = self.state != CircuitState.CLOSED
            self.failure_count = 0
            self.opened_at = None
            self.cooldown_until = None
            self.last_error = None
            self.last_status_code = None
            self.retry_after_seconds = None
            self.half_open_probe_in_flight = False
            self.half_open_probe_started_at = None
            self._half_open_probe_token = None
            self.state = CircuitState.CLOSED
            if was_degraded:
                self._append_event("RECOVERED_CLOSED", "Provider recovered to CLOSED")

    def record_failure(
        self,
        error: str = "",
        status_code: Optional[int] = None,
        retry_after_seconds: Optional[float] = None,
    ) -> None:
        with self._lock:
            self.failure_count += 1
            self.half_open_probe_in_flight = False
            self.half_open_probe_started_at = None
            self._half_open_probe_token = None
            self.last_error = error[:240] if error else self.last_error
            if status_code is not None:
                self.last_status_code = int(status_code)

            should_open = (
                self.state == CircuitState.HALF_OPEN
                or self.failure_count >= self.failure_threshold
                or status_code == 429
            )
            if should_open:
                now = self.clock()
                effective_cooldown = (
                    min(RETRY_AFTER_BURST_MAX_SECONDS, max(RETRY_AFTER_BURST_MIN_SECONDS, float(retry_after_seconds)))
                    if retry_after_seconds is not None
                    else float(self.recovery_timeout_seconds)
                )
                self.retry_after_seconds = effective_cooldown if retry_after_seconds is not None else None
                self.state = CircuitState.OPEN
                self.opened_at = now
                self.cooldown_until = now + effective_cooldown
                self._append_event(
                    "CIRCUIT_OPENED",
                    error or f"Tripped (HTTP {status_code})",
                    status_code=status_code,
                )
                logger.warning(
                    "CircuitBreaker OPEN target=%s status_code=%s failures=%s cooldown_s=%.1f",
                    self.name,
                    status_code,
                    self.failure_count,
                    effective_cooldown,
                )
            else:
                self._append_event("FAILURE_RECORDED", error or "Transient provider error", status_code=status_code)

    def snapshot(self) -> Dict[str, Any]:
        with self._lock:
            return {
                "provider": self.name,
                "state": self.state.value,
                "failure_count": self.failure_count,
                "failure_threshold": self.failure_threshold,
                "recovery_timeout_seconds": self.recovery_timeout_seconds,
                "cooldown_remaining_seconds": self.cooldown_remaining_seconds(),
                "half_open_probe_in_flight": self.half_open_probe_in_flight,
                "last_status_code": self.last_status_code,
                "retry_after_seconds": self.retry_after_seconds,
                "last_error": self.last_error,
                "recent_events": list(self.events[-5:]),
            }


def _mask_key_preview(raw_key: str) -> str:
    cleaned = (raw_key or "").strip()
    if len(cleaned) >= 4:
        return f"••••{cleaned[-4:]}"
    return "***" if cleaned else ""


def _resolve_canonical_slot_name(slot_name: Optional[str]) -> str:
    raw = str(slot_name or "").strip().upper().replace(" ", "_")
    alias_map = {
        "GEMINI_API_KEY": "GEMINI_PRIMARY",
        "GEMINI_API_KEY1": "GEMINI_PRIMARY",
        "GEMINI_API_KEY_1": "GEMINI_PRIMARY",
        "GEMINI_API_KEY2": "GEMINI_BACKUP_2",
        "GEMINI_API_KEY_2": "GEMINI_BACKUP_2",
        "GEMINI_API_KEY3": "GEMINI_BACKUP_3",
        "GEMINI_API_KEY_3": "GEMINI_BACKUP_3",
        "GROQ_API_KEY": "GROQ_PRIMARY",
        "OPENROUTER_API_KEY": "OPENROUTER_PRIMARY",
    }
    return alias_map.get(raw, raw or "UNSPECIFIED")


def _resolve_provider_for_model(model_id: Optional[str]) -> Optional[str]:
    cleaned = (model_id or "").strip().lower()
    if not cleaned:
        return None
    if cleaned.startswith("llama"):
        return "groq"
    if cleaned.startswith("openrouter/"):
        return "openrouter"
    if cleaned.startswith("gemini"):
        return "gemini"
    return None


def _is_model_not_found_error(status_code: Optional[int], error_text: str) -> bool:
    if status_code == 404:
        return True
    lowered = (error_text or "").lower()
    if status_code == 400 and any(
        needle in lowered
        for needle in (
            "model_not_found",
            "does not exist",
            "not found",
            "not supported for generatecontent",
            "unknown model",
        )
    ):
        return True
    return "model_not_found" in lowered


def _is_context_overflow_error(status_code: Optional[int], error_text: str) -> bool:
    if status_code not in (400, 413):
        return False
    lowered = (error_text or "").lower()
    return any(
        needle in lowered
        for needle in (
            "context_length_exceeded",
            "context length",
            "maximum context",
            "too many tokens",
            "token limit",
            "prompt is too long",
            "exceeds the maximum number of tokens",
            "reduce the length",
        )
    )


def _is_transient_http_status(status_code: Optional[int]) -> bool:
    return status_code in (408, 500, 502, 503, 504, 529)


def _trim_messages_for_context(messages: List[Dict[str, str]]) -> Optional[List[Dict[str, str]]]:
    """
    Ořeže nejstarší tahy historie konverzace při zachování systémové instrukce a posledního dotazu.
    Vrací None, pokud už není co bezpečně zkrátit.
    """
    if len(messages) > 2:
        system_msgs = [m for m in messages[:-1] if m.get("role") == "system"]
        non_system_tail = [m for m in messages[:-1] if m.get("role") != "system"]
        last_msg = messages[-1]
        if non_system_tail:
            # Odstraníme nejstarší polovinu historie (minimálně 1 zprávu)
            drop_count = max(1, len(non_system_tail) // 2)
            trimmed = system_msgs + non_system_tail[drop_count:] + [last_msg]
            if len(trimmed) < len(messages):
                return trimmed

    # Pokud zbývá už jen 1–2 zprávy, zkrátíme extrémně dlouhý obsah posledního vstupu zleva
    if messages:
        last = dict(messages[-1])
        content = str(last.get("content") or "")
        if len(content) > 4000:
            last["content"] = content[-3500:]
            return list(messages[:-1]) + [last]
    return None


_SECRET_PATTERNS = (
    re.compile(r"AIza[0-9A-Za-z\-_]{16,}"),
    re.compile(r"AQ\.[0-9A-Za-z\-_]{16,}"),
    re.compile(r"gsk_[0-9A-Za-z\-_]{16,}"),
    re.compile(r"sk-(?:or-v1-)?[0-9A-Za-z\-_]{16,}"),
    re.compile(r"(?i)bearer\s+[0-9A-Za-z\-_.=]{12,}"),
    re.compile(r"(?i)(?:api[_-]?key|x-goog-api-key|key|token)=[^\s&\"']+"),
)


def _sanitize_error_snippet(raw_text: str) -> str:
    """Odstraní potenciální klíče, tokeny i stack trace z chybové zprávy před uložením do telemetrie."""
    if not raw_text:
        return ""
    cleaned = str(raw_text).replace("\n", " ").replace("\r", " ").strip()
    if "Traceback (most recent call last):" in cleaned:
        cleaned = cleaned.split("Traceback (most recent call last):", 1)[0].strip() or "Internal backend error"
    vault_master = os.getenv("VAULT_MASTER_KEY", "").strip()
    if vault_master and len(vault_master) >= 6 and vault_master in cleaned:
        cleaned = cleaned.replace(vault_master, "[REDACTED_KEY]")
    for pat in _SECRET_PATTERNS:
        cleaned = pat.sub("[REDACTED_KEY]", cleaned)
    return cleaned[:220]


class LLMCascadeRouter:
    def __init__(self, agent_config_path: Optional[Path] = None):
        settings = OmnisSettings()
        self.groq_key = os.getenv("GROQ_API_KEY", "")
        self.gemini_entries: List[Dict[str, str]] = self._discover_env_gemini_entries()
        self.gemini_key = self.gemini_entries[0]["raw_key"] if self.gemini_entries else os.getenv("GEMINI_API_KEY", "")
        self.gemini_model = os.getenv("GEMINI_MODEL", settings.GEMINI_MODEL)
        self.execution_model = self.gemini_model
        self.key_rotation_mode: str = "AUTO"
        self.pinned_key_slot: Optional[str] = None
        self.active_key_slot: Optional[str] = self.gemini_entries[0]["slot_name"] if self.gemini_entries else None
        self.allow_failover_on_manual: bool = True
        self.openrouter_key = os.getenv("OPENROUTER_API_KEY", "")
        raw_mode = os.getenv("LLM_PROVIDER_MODE", settings.LLM_PROVIDER_MODE).lower()
        self.mode = raw_mode or "all"
        self.clock: Callable[[], float] = time.monotonic

        # Zpětně kompatibilní globální mapy jističů (např. pro ruční/testové přepnutí)
        self.breakers: Dict[str, ProviderCircuitBreaker] = {
            "groq": ProviderCircuitBreaker(name="groq"),
            "gemini": ProviderCircuitBreaker(name="gemini"),
            "openrouter": ProviderCircuitBreaker(name="openrouter"),
        }
        # PROČ: Izolace selhání per (provider, model_id) zabrání tomu, aby 429/404 na jednom modelu zablokovalo ostatní modely a poskytovatele.
        self.model_breakers: Dict[str, ProviderCircuitBreaker] = {}
        self.skipped_models: Dict[str, Dict[str, Any]] = {}
        # Modely vyřazené živou verifikací model_registry (404 / deprecated / nedostupné)
        self.unavailable_models: set[str] = set()
        self._provider_auth_blocked_until: Dict[str, float] = {}
        self.admin_alerts: List[Dict[str, Any]] = []
        self._last_http_failures: Dict[str, Dict[str, Any]] = {}

    def set_model_availability(
        self,
        provider: str,
        model_id: str,
        is_available: bool,
        reason: Optional[str] = None,
    ) -> None:
        """Synchronizuje manuální nebo verifikovaný stav dostupnosti modelu do aktivního plánu kaskády."""
        prov = str(provider or "").strip().lower()
        mid = str(model_id or "").strip()
        if not prov or not mid:
            return
        key = f"{prov}:{mid}"
        if is_available:
            self.unavailable_models.discard(key)
            self.skipped_models.pop(key, None)
        else:
            self.unavailable_models.add(key)
            self.skipped_models[key] = {
                "provider": prov,
                "model_id": mid,
                "status_code": 404 if reason == "not_found" else None,
                "reason": _sanitize_error_snippet(reason or "Model vyřazen verifikací katalogu."),
                "until": self.clock() + MODEL_SKIP_TTL_SECONDS,
            }

    def sync_unavailable_models(self, models: List[Dict[str, Any]]) -> None:
        """Aplikuje výsledky živé verifikace model_registry na plán kaskády."""
        for m in models:
            prov = str(m.get("provider") or "").strip().lower()
            mid = str(m.get("model_id") or "").strip()
            if not prov or not mid:
                continue
            avail = bool(m.get("is_available", True)) and bool(m.get("is_enabled", True))
            self.set_model_availability(
                provider=prov,
                model_id=mid,
                is_available=avail,
                reason=m.get("availability_reason"),
            )

    def _get_model_breaker(self, provider: str, model_id: str) -> ProviderCircuitBreaker:
        key = f"{provider}:{model_id}"
        breaker = self.model_breakers.get(key)
        if breaker is None:
            breaker = ProviderCircuitBreaker(
                name=key,
                failure_threshold=2,
                recovery_timeout_seconds=15.0,
                clock=self.clock,
            )
            self.model_breakers[key] = breaker
        return breaker

    def _is_model_skipped(self, provider: str, model_id: str) -> bool:
        key = f"{provider}:{model_id}"
        entry = self.skipped_models.get(key)
        if not entry:
            return False
        if self.clock() >= float(entry.get("until", 0.0)):
            self.skipped_models.pop(key, None)
            return False
        return True

    def _mark_model_skipped(self, provider: str, model_id: str, status_code: Optional[int], reason: str) -> None:
        key = f"{provider}:{model_id}"
        now = self.clock()
        self.skipped_models[key] = {
            "provider": provider,
            "model_id": model_id,
            "status_code": status_code,
            "reason": reason[:180],
            "until": now + MODEL_SKIP_TTL_SECONDS,
        }
        self._record_admin_alert(
            provider=provider,
            model_id=model_id,
            status_code=status_code,
            message=f"Model {model_id} označen jako dočasně nedostupný ({MODEL_SKIP_TTL_SECONDS:.0f}s): {reason}",
        )

    def _record_admin_alert(
        self,
        *,
        provider: str,
        model_id: Optional[str],
        status_code: Optional[int],
        message: str,
    ) -> None:
        alert = {
            "provider": provider,
            "model_id": model_id,
            "status_code": status_code,
            "message": _sanitize_error_snippet(message),
            "timestamp": time.time(),
        }
        self.admin_alerts.append(alert)
        if len(self.admin_alerts) > 25:
            self.admin_alerts = self.admin_alerts[-25:]

    def _discover_env_gemini_entries(self) -> List[Dict[str, str]]:
        candidates = [
            ("GEMINI_PRIMARY", ["GEMINI_API_KEY", "GEMINI_API_KEY1", "GEMINI_API_KEY_1"]),
            ("GEMINI_BACKUP_2", ["GEMINI_API_KEY2", "GEMINI_API_KEY_2"]),
            ("GEMINI_BACKUP_3", ["GEMINI_API_KEY3", "GEMINI_API_KEY_3"]),
        ]
        entries: List[Dict[str, str]] = []
        seen = set()
        for slot_name, env_names in candidates:
            for env_name in env_names:
                val = os.getenv(env_name, "").strip()
                if val and val not in seen:
                    seen.add(val)
                    entries.append({
                        "slot_name": slot_name,
                        "raw_key": val,
                        "masked": _mask_key_preview(val),
                    })
                    break
        return entries

    def _normalize_gemini_entries(self, raw_entries: Any) -> List[Dict[str, str]]:
        normalized: List[Dict[str, str]] = []
        seen = set()
        for idx, item in enumerate(raw_entries or []):
            if isinstance(item, dict):
                slot_name = str(item.get("slot_name") or item.get("name") or f"GEMINI_SLOT_{idx + 1}").strip().upper()
                raw_key = str(item.get("raw_key") or "").strip()
            elif isinstance(item, (list, tuple)) and len(item) >= 2:
                slot_name = str(item[0] or f"GEMINI_SLOT_{idx + 1}").strip().upper()
                raw_key = str(item[1] or "").strip()
            else:
                continue
            if not raw_key or raw_key in seen:
                continue
            seen.add(raw_key)
            normalized.append({
                "slot_name": slot_name,
                "raw_key": raw_key,
                "masked": _mask_key_preview(raw_key),
            })
        return normalized

    def reload_from_vault(self, vault_config: Dict[str, Any]) -> None:
        """Za běhu aktualizuje API klíče (vč. 3-klíčové sekvence Gemini), endpointy a režim směrování."""
        if "gemini_entries" in vault_config:
            self.gemini_entries = self._normalize_gemini_entries(vault_config.get("gemini_entries"))
            self.gemini_key = self.gemini_entries[0]["raw_key"] if self.gemini_entries else ""
        elif "gemini_key" in vault_config:
            self.gemini_key = str(vault_config["gemini_key"] or "").strip()
            if self.gemini_key:
                self.gemini_entries = [{
                    "slot_name": str(vault_config.get("active_key_slot") or "GEMINI_PRIMARY"),
                    "raw_key": self.gemini_key,
                    "masked": _mask_key_preview(self.gemini_key),
                }]
            else:
                self.gemini_entries = []

        if "groq_key" in vault_config:
            self.groq_key = str(vault_config["groq_key"] or "").strip()
        if "openrouter_key" in vault_config:
            self.openrouter_key = str(vault_config["openrouter_key"] or "").strip()
        if vault_config.get("gemini_model"):
            self.gemini_model = str(vault_config["gemini_model"]).strip()
        if vault_config.get("execution_model"):
            self.execution_model = str(vault_config["execution_model"]).strip()
        if vault_config.get("provider_mode") or vault_config.get("mode"):
            mode_val = str(vault_config.get("provider_mode") or vault_config.get("mode")).strip().lower()
            self.mode = mode_val or "all"
        if "key_rotation_mode" in vault_config and vault_config["key_rotation_mode"]:
            mode_up = str(vault_config["key_rotation_mode"]).strip().upper()
            if mode_up in ("AUTO", "MANUAL"):
                self.key_rotation_mode = mode_up
        if "pinned_key_slot" in vault_config:
            pinned = vault_config.get("pinned_key_slot")
            self.pinned_key_slot = str(pinned).strip().upper() if pinned else None
        if "active_key_slot" in vault_config:
            active_slot = vault_config.get("active_key_slot")
            self.active_key_slot = str(active_slot).strip().upper() if active_slot else (
                self.gemini_entries[0]["slot_name"] if self.gemini_entries else None
            )
        elif self.gemini_entries and not self.active_key_slot:
            self.active_key_slot = self.gemini_entries[0]["slot_name"]
        if "allow_failover_on_manual" in vault_config and vault_config["allow_failover_on_manual"] is not None:
            self.allow_failover_on_manual = bool(vault_config["allow_failover_on_manual"])

        if vault_config.get("reset_breakers"):
            for b in self.breakers.values():
                b.record_success()
            for mb in self.model_breakers.values():
                mb.record_success()
            self.skipped_models.clear()
            self._provider_auth_blocked_until.clear()
        logger.info(
            "LLMCascadeRouter reloaded from vault (mode=%s, key_seq=%s, gemini_slots=%d, has_groq=%s, has_openrouter=%s)",
            self.mode,
            self.key_rotation_mode,
            len(self.gemini_entries),
            bool(self.groq_key),
            bool(self.openrouter_key),
        )

    def _ordered_gemini_candidates(self, preferred_key_slot: Optional[str] = None) -> List[Dict[str, str]]:
        entries = list(self.gemini_entries)
        if not entries and self.gemini_key:
            entries = [{
                "slot_name": self.active_key_slot or "GEMINI_PRIMARY",
                "raw_key": self.gemini_key,
                "masked": _mask_key_preview(self.gemini_key),
            }]
        if not entries:
            return []

        target_slot = (
            preferred_key_slot.strip().upper()
            if preferred_key_slot
            else (
                self.pinned_key_slot.strip().upper()
                if (self.key_rotation_mode == "MANUAL" and self.pinned_key_slot)
                else (self.active_key_slot.strip().upper() if self.active_key_slot else None)
            )
        )
        start_idx = 0
        if target_slot:
            for idx, item in enumerate(entries):
                if item["slot_name"].upper() == target_slot:
                    start_idx = idx
                    break

        if self.key_rotation_mode == "MANUAL" and not self.allow_failover_on_manual and (preferred_key_slot or self.pinned_key_slot):
            return [entries[start_idx]]

        total = len(entries)
        return [entries[(start_idx + offset) % total] for offset in range(total)]

    def _sync_key_pool_slot(self, slot_name: str, success: bool, error_detail: Optional[str] = None) -> None:
        try:
            from backend.gemini_service import key_pool

            idx = key_pool.find_entry_index(slot_name)
            if idx is None:
                return
            entry = key_pool.entries[idx]
            if success:
                key_pool.mark_success(entry)
                self.active_key_slot = entry.name
            else:
                next_entry = key_pool.mark_exhausted(entry, error_detail or "Cascade HTTP failure")
                if next_entry is not None:
                    self.active_key_slot = next_entry.name
        except Exception as exc:
            logger.warning("Failed to sync key pool slot '%s': %s", slot_name, exc)

    def _record_http_failure_meta(
        self,
        provider: str,
        status_code: int,
        retry_after_header: Optional[str],
        detail: str = "",
        model_id: Optional[str] = None,
    ) -> None:
        retry_after = parse_retry_after_seconds(retry_after_header) if status_code == 429 else None
        meta = {
            "status_code": status_code,
            "retry_after_seconds": retry_after,
            "detail": _sanitize_error_snippet(detail),
            "model_id": model_id,
        }
        self._last_http_failures[provider] = meta
        if model_id:
            self._last_http_failures[f"{provider}:{model_id}"] = meta

    def _pop_http_failure_meta(self, provider: str, model_id: Optional[str] = None) -> Dict[str, Any]:
        if model_id:
            specific = self._last_http_failures.pop(f"{provider}:{model_id}", None)
            if specific is not None:
                self._last_http_failures.pop(provider, None)
                return specific
        return self._last_http_failures.pop(provider, {})

    def _classify_exception_meta(self, exc: Exception) -> Dict[str, Any]:
        msg = str(exc or "")
        lowered = msg.lower()
        status_code: Optional[int] = None
        for code in (429, 404, 403, 401, 400, 504, 503, 502, 500, 529):
            if f" {code}" in lowered or lowered.startswith(str(code)) or f"http {code}" in lowered or f"status {code}" in lowered:
                status_code = code
                break
        if status_code is None and ("timeout" in lowered or isinstance(exc, asyncio.TimeoutError)):
            status_code = 504
        retry_after = 15.0 if status_code == 429 else None
        return {
            "status_code": status_code,
            "retry_after_seconds": retry_after,
            "detail": _sanitize_error_snippet(msg),
        }

    def get_breaker_status(self) -> Dict[str, Any]:
        snapshots = {k: b.snapshot() for k, b in self.breakers.items()}
        model_snapshots = {k: b.snapshot() for k, b in self.model_breakers.items()}
        tripped_providers = [k for k, b in self.breakers.items() if b.state != CircuitState.CLOSED]
        tripped_models = [k for k, b in self.model_breakers.items() if b.state != CircuitState.CLOSED]
        now = self.clock()
        active_skips = {
            k: {
                "provider": v["provider"],
                "model_id": v["model_id"],
                "status_code": v["status_code"],
                "reason": v["reason"],
                "remaining_seconds": round(max(0.0, float(v["until"]) - now), 1),
            }
            for k, v in self.skipped_models.items()
            if float(v.get("until", 0.0)) > now
        }
        max_cooldown = max(
            [s["cooldown_remaining_seconds"] for s in snapshots.values()]
            + [s["cooldown_remaining_seconds"] for s in model_snapshots.values()],
            default=0.0,
        )
        cascade_state = CircuitState.CLOSED
        if any(b.state == CircuitState.OPEN for b in self.breakers.values()) or any(
            mb.state == CircuitState.OPEN for mb in self.model_breakers.values()
        ) or len(active_skips) > 0:
            cascade_state = CircuitState.OPEN
        elif any(b.state == CircuitState.HALF_OPEN for b in self.breakers.values()) or any(
            mb.state == CircuitState.HALF_OPEN for mb in self.model_breakers.values()
        ):
            cascade_state = CircuitState.HALF_OPEN

        return {
            "mode": self.mode,
            "execution_model": self.execution_model,
            "key_rotation_mode": self.key_rotation_mode,
            "pinned_key_slot": self.pinned_key_slot,
            "active_key_slot": self.active_key_slot,
            "allow_failover_on_manual": self.allow_failover_on_manual,
            "gemini_pool_size": len(self.gemini_entries) or (1 if self.gemini_key else 0),
            "cascade_state": cascade_state.value,
            "degraded_mode": cascade_state != CircuitState.CLOSED,
            "tripped_providers": tripped_providers,
            "tripped_models": tripped_models,
            "skipped_models": active_skips,
            "max_cooldown_remaining_seconds": max_cooldown,
            "breakers": snapshots,
            "model_breakers": model_snapshots,
            "admin_alerts": list(self.admin_alerts[-5:]),
        }

    async def _call_openai_compatible(
        self,
        base_url: str,
        api_key: str,
        model: str,
        messages: List[Dict[str, str]],
        timeout: float = 15.0,
        temperature: float = 0.3,
        max_tokens: int = 1500,
        provider_key: Optional[str] = None,
    ) -> Optional[str]:
        if httpx is None:
            return None
        headers = {"Content-Type": "application/json"}
        if api_key:
            headers["Authorization"] = f"Bearer {api_key}"

        payload = {
            "model": model,
            "messages": messages,
            "temperature": temperature,
            "max_tokens": max_tokens,
        }

        async with httpx.AsyncClient(timeout=max(1.0, float(timeout))) as client:
            resp = await client.post(f"{base_url.rstrip('/')}/chat/completions", json=payload, headers=headers)
            if resp.status_code == 200:
                if provider_key:
                    self._pop_http_failure_meta(provider_key, model)
                data = resp.json()
                choices = data.get("choices") or []
                if not choices:
                    if provider_key:
                        self._record_http_failure_meta(provider_key, 502, None, "Empty choices array", model_id=model)
                    return None
                msg = (choices[0].get("message") or {})
                content = msg.get("content")
                if not isinstance(content, str) or not content.strip():
                    if provider_key:
                        self._record_http_failure_meta(provider_key, 502, None, "Blank completion content", model_id=model)
                    return None
                return content
            body_text = ""
            try:
                body_text = str(getattr(resp, "text", "") or "")
                if not body_text and callable(getattr(resp, "json", None)):
                    body_text = str(resp.json())
            except Exception:
                body_text = ""
            if provider_key:
                self._record_http_failure_meta(
                    provider_key,
                    resp.status_code,
                    resp.headers.get("Retry-After"),
                    detail=body_text,
                    model_id=model,
                )
            logger.warning("Provider at %s (%s) returned status %s", base_url, model, resp.status_code)
        return None

    async def _call_gemini_rest(
        self,
        api_key: str,
        messages: List[Dict[str, str]],
        timeout: float = 15.0,
        model_override: Optional[str] = None,
    ) -> Optional[str]:
        if not api_key or httpx is None:
            return None
        model = model_override or self.gemini_model or os.getenv("GEMINI_MODEL", OmnisSettings().GEMINI_MODEL)
        url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent"
        headers = {"x-goog-api-key": api_key, "Content-Type": "application/json"}

        system_parts: List[str] = []
        formatted_contents = []
        for m in messages:
            msg_role = (m.get("role") or "user").lower()
            text_val = str(m.get("content") or "")
            if not text_val.strip():
                continue
            if msg_role == "system":
                system_parts.append(text_val)
            else:
                role = "user" if msg_role == "user" else "model"
                formatted_contents.append({"role": role, "parts": [{"text": text_val}]})

        if not formatted_contents:
            formatted_contents.append({"role": "user", "parts": [{"text": "\n".join(system_parts) or "Ahoj"}]})

        payload: Dict[str, Any] = {
            "contents": formatted_contents,
            "generationConfig": {"temperature": 0.2},
        }
        if system_parts:
            payload["systemInstruction"] = {"parts": [{"text": "\n\n".join(system_parts)}]}

        async with httpx.AsyncClient(timeout=max(1.0, float(timeout))) as client:
            resp = await client.post(url, json=payload, headers=headers)
            if resp.status_code == 200:
                self._pop_http_failure_meta("gemini", model)
                data = resp.json()
                candidates = data.get("candidates", [])
                if candidates:
                    first = candidates[0]
                    parts = first.get("content", {}).get("parts", [])
                    text_out = "".join(str(p.get("text", "")) for p in parts if isinstance(p, dict))
                    if text_out.strip():
                        return text_out
                    finish_reason = first.get("finishReason") or "EMPTY_CANDIDATE"
                    self._record_http_failure_meta(
                        "gemini",
                        502,
                        None,
                        detail=f"Empty candidate ({finish_reason})",
                        model_id=model,
                    )
                    return None
                self._record_http_failure_meta("gemini", 502, None, detail="No candidates returned", model_id=model)
                return None

            body_text = ""
            try:
                body_text = str(getattr(resp, "text", "") or "")
                if not body_text and callable(getattr(resp, "json", None)):
                    body_text = str(resp.json())
            except Exception:
                body_text = ""
            self._record_http_failure_meta(
                "gemini",
                resp.status_code,
                resp.headers.get("Retry-After"),
                detail=body_text,
                model_id=model,
            )
            logger.warning("Gemini REST API (%s) returned status %s", model, resp.status_code)
        return None

    def _build_diverse_execution_plan(
        self,
        *,
        active_mode: str,
        target_model: Optional[str],
        preferred_provider: Optional[str],
    ) -> List[Tuple[str, str]]:
        """
        Sestaví plán průchodu tak, aby při selhání primárního modelu/poskytovatele
        následoval nejdříve jiný nezávislý poskytovatel a teprve poté sekundární modely.
        """
        cloud_order = ["groq", "gemini", "openrouter"]
        default_order = cloud_order
        if active_mode == "all" or not active_mode:
            tier_order = list(default_order)
            if preferred_provider in tier_order:
                tier_order.remove(preferred_provider)
                tier_order.insert(0, preferred_provider)
        elif active_mode in ("groq", "gemini", "openrouter"):
            tier_order = [active_mode]
        else:
            tier_order = list(default_order)

        default_gemini = self.gemini_model or os.getenv("GEMINI_MODEL", OmnisSettings().GEMINI_MODEL)
        gemini_models: List[str] = []
        for m in (
            target_model if preferred_provider == "gemini" else None,
            default_gemini,
            *DEFAULT_GEMINI_FALLBACK_MODELS,
        ):
            if m and m not in gemini_models:
                gemini_models.append(m)

        provider_models: Dict[str, List[str]] = {
            "groq": [target_model] if preferred_provider == "groq" and target_model else [DEFAULT_GROQ_MODEL],
            "gemini": gemini_models,
            "openrouter": [target_model] if preferred_provider == "openrouter" and target_model else [DEFAULT_OPENROUTER_MODEL],
        }
        # Vyřadíme modely trvale označené jako nedostupné (404 / deprecated) z aktivního plánu,
        # ale pokud by byly vyřazené všechny modely u poskytovatele, necháme explicitní záznam v tier_attempts.
        for prov_key in list(provider_models.keys()):
            filtered = [
                m for m in provider_models[prov_key]
                if f"{prov_key}:{m}" not in self.unavailable_models
            ]
            if filtered:
                provider_models[prov_key] = filtered

        plan: List[Tuple[str, str]] = []
        max_depth = max((len(provider_models[p]) for p in tier_order), default=0)
        for depth in range(max_depth):
            for provider in tier_order:
                models_for_p = provider_models[provider]
                if depth < len(models_for_p):
                    plan.append((provider, models_for_p[depth]))
        return plan

    async def _invoke_slot_with_recovery(
        self,
        *,
        provider: str,
        model_id: str,
        messages: List[Dict[str, str]],
        deadline_monotonic: float,
        gemini_candidate: Optional[Dict[str, str]] = None,
    ) -> Tuple[Optional[str], Dict[str, Any]]:
        """
        Provede volání konkrétního slotu se sdíleným deadlinem, ořezem kontextu (1x)
        a maximálně jedním rychlým jitterovaným opakovaním pro dočasné chyby 5xx/síť.
        """
        current_messages = list(messages)
        trimmed_once = False
        retried_transient = False

        while True:
            remaining = deadline_monotonic - self.clock()
            if remaining <= 0.6:
                return None, {"status_code": 504, "detail": "Cascade deadline exhausted", "timeout": True}

            per_call_timeout = min(15.0 if provider == "openrouter" else 12.0, max(1.5, remaining - 0.3))
            meta: Dict[str, Any] = {}
            exc_obj: Optional[Exception] = None
            raw_res: Optional[str] = None

            try:
                if provider == "groq":
                    raw_res = await self._call_openai_compatible(
                        "https://api.groq.com/openai/v1",
                        self.groq_key,
                        model_id,
                        current_messages,
                        timeout=per_call_timeout,
                        provider_key="groq",
                    )
                elif provider == "openrouter":
                    raw_res = await self._call_openai_compatible(
                        "https://openrouter.ai/api/v1",
                        self.openrouter_key,
                        model_id,
                        current_messages,
                        timeout=per_call_timeout,
                        provider_key="openrouter",
                    )
                elif provider == "gemini" and gemini_candidate is not None:
                    raw_res = await self._call_gemini_rest(
                        gemini_candidate["raw_key"],
                        current_messages,
                        timeout=per_call_timeout,
                        model_override=model_id,
                    )
            except Exception as exc:
                exc_obj = exc
                meta = self._classify_exception_meta(exc)

            if isinstance(raw_res, str) and raw_res.strip():
                return raw_res, {}

            if exc_obj is None:
                meta = self._pop_http_failure_meta(provider, model_id)
                if not meta:
                    meta = {"status_code": 502, "detail": "Empty response"}

            status_code = meta.get("status_code")
            detail_str = str(meta.get("detail") or (str(exc_obj) if exc_obj else ""))

            # 1. Context overflow -> ořež nejstarší tahy a jednorázově zopakuj
            if not trimmed_once and _is_context_overflow_error(status_code, detail_str):
                trimmed = _trim_messages_for_context(current_messages)
                if trimmed is not None and (deadline_monotonic - self.clock()) > 3.0:
                    trimmed_once = True
                    current_messages = trimmed
                    logger.info("Context overflow on %s:%s -> trimmed history and retrying once", provider, model_id)
                    continue

            # 2. Dočasná chyba (500/502/503/529 nebo síť/timeout) -> max 1 rychlý jitter retry pokud zbývá rozpočet
            is_transient = (exc_obj is not None and status_code not in (400, 401, 403, 404, 429)) or _is_transient_http_status(status_code)
            if is_transient and not retried_transient and (deadline_monotonic - self.clock()) > 6.0:
                retried_transient = True
                jitter = random.uniform(0.15, 0.45)
                if (deadline_monotonic - self.clock()) > (jitter + 2.0):
                    await asyncio.sleep(jitter)
                    continue

            return None, meta

    async def generate_completion(
        self,
        messages: List[Dict[str, str]],
        override_mode: Optional[str] = None,
        preferred_model: Optional[str] = None,
        preferred_key_slot: Optional[str] = None,
        deadline_monotonic: Optional[float] = None,
    ) -> Dict[str, Any]:
        """
        Spustí odolné kaskádové volání LLM poskytovatelů s izolací jističů per (provider, model_id),
        sdíleným časovým rozpočtem, diverzitou poskytovatelů a 3-klíčovou sekvencí Gemini.
        """
        now = self.clock()
        effective_deadline = (
            deadline_monotonic
            if deadline_monotonic is not None
            else now + DEFAULT_CASCADE_DEADLINE_SECONDS
        )

        active_mode = (override_mode or self.mode).lower()
        target_model = (preferred_model or "").strip() or None
        preferred_provider = _resolve_provider_for_model(target_model)

        if preferred_key_slot and (override_mode is None or active_mode == "all"):
            if not preferred_provider:
                preferred_provider = "gemini"

        execution_plan = self._build_diverse_execution_plan(
            active_mode=active_mode,
            target_model=target_model,
            preferred_provider=preferred_provider,
        )

        tiers_tried: List[str] = []
        tier_attempts: List[Dict[str, Any]] = []
        skipped_open_breakers: List[str] = []
        provider_auth_failed: set[str] = set()
        had_rate_limit = False
        had_auth_error = False
        had_timeout = False
        min_retry_after: Optional[float] = None
        provider_errors: List[str] = []

        tier_labels = {
            "groq": "Tier 1 (GroqCloud)",
            "gemini": "Tier 2 (Google Gemini Free Tier)",
            "openrouter": "Tier 3 (OpenRouter Free)",
        }
        tier_indices = {
            "groq": 1,
            "gemini": 2,
            "openrouter": 3,
        }
        provider_ssot = {
            "groq": "GROQ",
            "gemini": "GEMINI",
            "openrouter": "OPENROUTER",
        }

        for provider, model_id in execution_plan:
            if (effective_deadline - self.clock()) <= 0.6:
                had_timeout = True
                break

            # Přeskoč poskytovatele bez klíče/URL v trezoru
            if provider == "groq" and not self.groq_key:
                continue
            if provider == "openrouter" and not self.openrouter_key:
                continue
            gemini_candidates: List[Dict[str, str]] = []
            if provider == "gemini":
                gemini_candidates = self._ordered_gemini_candidates(preferred_key_slot=preferred_key_slot)
                if not gemini_candidates:
                    continue

            # Zkontroluj dočasně zneplatněný klíč poskytovatele (401/403)
            auth_until = self._provider_auth_blocked_until.get(provider, 0.0)
            if provider in provider_auth_failed or (auth_until > self.clock()):
                continue

            # Respektuj explicitní/ruční globální přerušení poskytovatele
            provider_breaker = self.breakers[provider]
            slot_default = (
                "GROQ_PRIMARY"
                if provider == "groq"
                else ("OPENROUTER_PRIMARY" if provider == "openrouter" else (self.active_key_slot or "GEMINI_PRIMARY"))
            )
            provider_allowed, provider_probe_token = provider_breaker.try_acquire_request()
            if not provider_allowed:
                if provider not in skipped_open_breakers:
                    skipped_open_breakers.append(provider)
                if provider_breaker.retry_after_seconds:
                    rem = provider_breaker.cooldown_remaining_seconds()
                    if rem > 0:
                        min_retry_after = rem if min_retry_after is None else min(min_retry_after, rem)
                tier_attempts.append(
                    {
                        "tier": tier_indices[provider],
                        "tier_index": tier_indices[provider],
                        "provider": provider_ssot[provider],
                        "model_id": model_id,
                        "slot_alias": slot_default,
                        "http_status": provider_breaker.last_status_code,
                        "latency_ms": 0,
                        "error_code": "CIRCUIT_OPEN",
                        "error_detail": _sanitize_error_snippet(f"Jistič poskytovatele {provider} je OPEN ({provider_breaker.last_error or 'cooldown'})."),
                        "retry_scope": "BURST",
                    }
                )
                continue

            # Izolovaný skip & circuit breaker pro konkrétní (provider, model_id)
            if self._is_model_skipped(provider, model_id):
                if provider_probe_token is not None:
                    provider_breaker.release_probe_lock(provider_probe_token)
                skip_info = self.skipped_models.get(f"{provider}:{model_id}", {})
                tier_attempts.append(
                    {
                        "tier": tier_indices[provider],
                        "tier_index": tier_indices[provider],
                        "provider": provider_ssot[provider],
                        "model_id": model_id,
                        "slot_alias": slot_default,
                        "http_status": skip_info.get("status_code"),
                        "latency_ms": 0,
                        "error_code": "MODEL_SKIPPED",
                        "error_detail": _sanitize_error_snippet(str(skip_info.get("reason") or f"Model {model_id} byl přeskočen (404/vyřazen).")),
                        "retry_scope": None,
                    }
                )
                continue

            model_breaker = self._get_model_breaker(provider, model_id)
            model_allowed, model_probe_token = model_breaker.try_acquire_request()
            if not model_allowed:
                if provider_probe_token is not None:
                    provider_breaker.release_probe_lock(provider_probe_token)
                slot_tag = f"{provider}:{model_id}"
                if slot_tag not in skipped_open_breakers:
                    skipped_open_breakers.append(slot_tag)
                rem = model_breaker.cooldown_remaining_seconds()
                if rem > 0:
                    min_retry_after = rem if min_retry_after is None else min(min_retry_after, rem)
                tier_attempts.append(
                    {
                        "tier": tier_indices[provider],
                        "tier_index": tier_indices[provider],
                        "provider": provider_ssot[provider],
                        "model_id": model_id,
                        "slot_alias": slot_default,
                        "http_status": model_breaker.last_status_code,
                        "latency_ms": 0,
                        "error_code": "MODEL_CIRCUIT_OPEN",
                        "error_detail": _sanitize_error_snippet(f"Jistič modelu {model_id} je OPEN ({model_breaker.last_error or 'cooldown'})."),
                        "retry_scope": "BURST",
                    }
                )
                continue

            label = tier_labels[provider]
            if label not in tiers_tried:
                tiers_tried.append(label)

            if provider in ("groq", "openrouter"):
                slot_alias = slot_default
                attempt_start = self.clock()
                probe_settled = False
                try:
                    res_text, meta = await self._invoke_slot_with_recovery(
                        provider=provider,
                        model_id=model_id,
                        messages=messages,
                        deadline_monotonic=effective_deadline,
                    )
                    probe_settled = True
                finally:
                    if not probe_settled:
                        if model_probe_token is not None:
                            model_breaker.release_probe_lock(model_probe_token)
                        if provider_probe_token is not None:
                            provider_breaker.release_probe_lock(provider_probe_token)
                latency_ms = max(0, int(round((self.clock() - attempt_start) * 1000.0)))
                if res_text:
                    provider_breaker.record_success()
                    model_breaker.record_success()
                    tier_attempts.append(
                        {
                            "tier": tier_indices[provider],
                            "tier_index": tier_indices[provider],
                            "provider": provider_ssot[provider],
                            "model_id": model_id,
                            "slot_alias": slot_alias,
                            "http_status": 200,
                            "latency_ms": latency_ms,
                            "error_code": None,
                            "error_detail": None,
                            "retry_scope": None,
                        }
                    )
                    provider_display = "Tier 1: GroqCloud" if provider == "groq" else "Tier 3: OpenRouter Free"
                    return {
                        "status": "success",
                        "provider": provider_display,
                        "model_used": model_id,
                        "key_slot_used": slot_alias,
                        "cascade_state": CircuitState.CLOSED.value,
                        "tier_attempts": tier_attempts,
                        "content": res_text,
                    }

                status_code = meta.get("status_code")
                detail_str = str(meta.get("detail") or "Provider failure")
                provider_errors.append(f"{provider}:{model_id}={status_code or 'err'}")
                tier_attempts.append(
                    {
                        "tier": tier_indices[provider],
                        "tier_index": tier_indices[provider],
                        "provider": provider_ssot[provider],
                        "model_id": model_id,
                        "slot_alias": slot_alias,
                        "http_status": status_code,
                        "latency_ms": latency_ms,
                        "error_code": f"HTTP_{status_code}" if status_code else "PROVIDER_ERROR",
                        "error_detail": _sanitize_error_snippet(detail_str),
                        "retry_scope": "BURST" if status_code == 429 else None,
                    }
                )
                if meta.get("timeout") or status_code == 504:
                    had_timeout = True

                if status_code in (401, 403):
                    had_auth_error = True
                    provider_auth_failed.add(provider)
                    self._provider_auth_blocked_until[provider] = self.clock() + AUTH_SKIP_TTL_SECONDS
                    provider_breaker.record_failure(detail_str, status_code=status_code)
                    self._record_admin_alert(
                        provider=provider,
                        model_id=model_id,
                        status_code=status_code,
                        message=f"Neplatný nebo odepřený API klíč pro {provider} (HTTP {status_code}).",
                    )
                    continue

                if _is_model_not_found_error(status_code, detail_str):
                    self._mark_model_skipped(provider, model_id, status_code, detail_str)
                    continue

                retry_sec = meta.get("retry_after_seconds")
                if status_code == 429:
                    had_rate_limit = True
                    eff_retry = retry_sec if retry_sec is not None else 15.0
                    min_retry_after = eff_retry if min_retry_after is None else min(min_retry_after, eff_retry)
                model_breaker.record_failure(
                    detail_str,
                    status_code=status_code,
                    retry_after_seconds=retry_sec,
                )
                provider_breaker.record_failure(
                    detail_str,
                    status_code=status_code,
                    retry_after_seconds=retry_sec,
                )
            else:
                # Gemini: projdeme kandidátní sloty klíčů pro vybraný model
                last_meta: Dict[str, Any] = {}
                auth_failed_slots = 0
                for cand in gemini_candidates:
                    if (effective_deadline - self.clock()) <= 0.6:
                        had_timeout = True
                        break
                    slot_name = _resolve_canonical_slot_name(cand["slot_name"])
                    raw_key = cand["raw_key"]
                    attempt_start = self.clock()
                    probe_settled = False
                    try:
                        res_text, meta = await self._invoke_slot_with_recovery(
                            provider="gemini",
                            model_id=model_id,
                            messages=messages,
                            deadline_monotonic=effective_deadline,
                            gemini_candidate=cand,
                        )
                        probe_settled = True
                    finally:
                        if not probe_settled:
                            if model_probe_token is not None:
                                model_breaker.release_probe_lock(model_probe_token)
                            if provider_probe_token is not None:
                                provider_breaker.release_probe_lock(provider_probe_token)
                    latency_ms = max(0, int(round((self.clock() - attempt_start) * 1000.0)))
                    if res_text:
                        self.active_key_slot = slot_name
                        self.gemini_key = raw_key
                        self._sync_key_pool_slot(slot_name, success=True)
                        provider_breaker.record_success()
                        model_breaker.record_success()
                        tier_attempts.append(
                            {
                                "tier": tier_indices["gemini"],
                                "tier_index": tier_indices["gemini"],
                                "provider": "GEMINI",
                                "model_id": model_id,
                                "slot_alias": slot_name,
                                "http_status": 200,
                                "latency_ms": latency_ms,
                                "error_code": None,
                                "error_detail": None,
                                "retry_scope": None,
                            }
                        )
                        return {
                            "status": "success",
                            "provider": "Tier 2: Google Gemini",
                            "model_used": model_id,
                            "key_slot_used": slot_name,
                            "key_masked": _mask_key_preview(raw_key),
                            "cascade_state": CircuitState.CLOSED.value,
                            "tier_attempts": tier_attempts,
                            "content": res_text,
                        }

                    last_meta = meta
                    status_code = meta.get("status_code")
                    detail_str = str(meta.get("detail") or f"HTTP {status_code or 'empty'}")
                    self._sync_key_pool_slot(slot_name, success=False, error_detail=f"HTTP {status_code or 'empty'}: {detail_str}")
                    tier_attempts.append(
                        {
                            "tier": tier_indices["gemini"],
                            "tier_index": tier_indices["gemini"],
                            "provider": "GEMINI",
                            "model_id": model_id,
                            "slot_alias": slot_name,
                            "http_status": status_code,
                            "latency_ms": latency_ms,
                            "error_code": f"HTTP_{status_code}" if status_code else "PROVIDER_ERROR",
                            "error_detail": _sanitize_error_snippet(detail_str),
                            "retry_scope": "BURST" if status_code == 429 else None,
                        }
                    )
                    if meta.get("timeout") or status_code == 504:
                        had_timeout = True

                    if status_code in (401, 403):
                        had_auth_error = True
                        auth_failed_slots += 1
                        self._record_admin_alert(
                            provider="gemini",
                            model_id=model_id,
                            status_code=status_code,
                            message=f"Gemini slot {slot_name} vrátil HTTP {status_code}.",
                        )
                        continue

                    if _is_model_not_found_error(status_code, detail_str):
                        self._mark_model_skipped("gemini", model_id, status_code, detail_str)
                        break

                last_code = last_meta.get("status_code")
                last_detail = str(last_meta.get("detail") or f"All {len(gemini_candidates)} Gemini slots failed")
                if last_code in (401, 403) and auth_failed_slots >= len(gemini_candidates):
                    provider_auth_failed.add("gemini")
                    self._provider_auth_blocked_until["gemini"] = self.clock() + AUTH_SKIP_TTL_SECONDS
                if not self._is_model_skipped("gemini", model_id):
                    retry_sec = last_meta.get("retry_after_seconds")
                    if last_code == 429:
                        had_rate_limit = True
                        eff_retry = retry_sec if retry_sec is not None else 15.0
                        min_retry_after = eff_retry if min_retry_after is None else min(min_retry_after, eff_retry)
                    model_breaker.record_failure(
                        last_detail,
                        status_code=last_code,
                        retry_after_seconds=retry_sec,
                    )
                    provider_breaker.record_failure(
                        last_detail,
                        status_code=last_code,
                        retry_after_seconds=retry_sec,
                    )
                    provider_errors.append(f"gemini:{model_id}={last_code or 'err'}")
                else:
                    provider_breaker.record_failure(last_detail, status_code=last_code)

        # Atomicky zajistíme, že vyčerpání kaskády přepne jistič do OPEN (nikdy CLOSED s 0 selháními při degraded fallbacku)
        if not any(b.state == CircuitState.OPEN for b in self.breakers.values()) and (tier_attempts or had_timeout):
            last_attempt = tier_attempts[-1] if tier_attempts else {}
            last_p = str(last_attempt.get("provider", "gemini")).lower()
            target_b = self.breakers.get(last_p) or self.breakers["gemini"]
            target_b.failure_count = max(target_b.failure_count, target_b.failure_threshold)
            target_b.record_failure(
                str(last_attempt.get("error_detail") or "LLM cascade exhausted"),
                status_code=last_attempt.get("http_status"),
                retry_after_seconds=min_retry_after,
            )

        breaker_status = self.get_breaker_status()
        retry_after_final = round(min_retry_after, 1) if min_retry_after is not None else None
        if not tiers_tried and not skipped_open_breakers:
            error_code = "NO_PROVIDER_CONFIGURED"
            user_message = "AI služba není na serveru momentálně nakonfigurována. Kontaktujte prosím správce."
        elif had_rate_limit or (skipped_open_breakers and min_retry_after is not None):
            error_code = "RATE_LIMITED"
            wait_sec = int(max(5, round(min_retry_after or 15)))
            user_message = f"AI služba je dočasně přetížená. Zkuste to prosím znovu za {wait_sec} sekund."
            retry_after_final = float(wait_sec)
        elif had_timeout:
            error_code = "DEADLINE_EXCEEDED"
            user_message = "Zpracování dotazu trvalo příliš dlouho. Zkuste prosím dotaz odeslat znovu."
        elif had_auth_error and not tiers_tried:
            error_code = "UNAUTHENTICATED_PROVIDER"
            user_message = "Přístup k AI poskytovateli je dočasně nedostupný. Kontaktujte prosím správce."
        else:
            error_code = "PROVIDERS_UNAVAILABLE"
            user_message = "AI služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."

        cascade_state_val = breaker_status.get("cascade_state") or CircuitState.OPEN.value
        # GUARD: Po budoucím zapojení sdíleného PG17 `provider_breaker_state` nesmí lokální
        # llm_cascade.py přepsat scope `DAILY_QUOTA` pocházející z DB jističe na `BURST`.
        effective_retry_scope = (
            "BURST" if (had_rate_limit or (skipped_open_breakers and min_retry_after is not None)) else None
        )
        provider_summary = {
            "cascade_state": cascade_state_val,
            "tiers_tried": tiers_tried,
            "tier_attempts": tier_attempts,
            "open_circuit_breakers": skipped_open_breakers,
            "skipped_models": list(breaker_status.get("skipped_models", {}).keys()),
            "failures": provider_errors[-10:],
            "retry_after_seconds": retry_after_final,
            "retry_scope": effective_retry_scope,
        }
        return {
            "status": "fallback",
            "degraded_mode": True,
            "cascade_state": cascade_state_val,
            "provider": f"CircuitBreaker {cascade_state_val}",
            "error_code": error_code,
            "user_message": user_message,
            "retry_after_seconds": retry_after_final,
            "retry_scope": effective_retry_scope,
            "provider_summary": provider_summary,
            "tiers_tried": tiers_tried,
            "tier_attempts": tier_attempts,
            "open_circuit_breakers": skipped_open_breakers,
            "breaker_status": breaker_status,
            "content": "",
            "error": (
                "Všechny cloudové LLM tiery v Server Vaultu jsou dočasně nedostupné nebo izolované "
                f"(Stav jističe: {cascade_state_val}; Vyzkoušeno tierů: {len(tier_attempts)}; "
                f"Otevřené jističe: {', '.join(skipped_open_breakers) or 'NONE'})."
            ),
        }


_llm_cascade_router: Optional[LLMCascadeRouter] = None


def get_llm_cascade() -> LLMCascadeRouter:
    global _llm_cascade_router
    if _llm_cascade_router is None:
        _llm_cascade_router = LLMCascadeRouter()
    return _llm_cascade_router
