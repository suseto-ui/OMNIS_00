"""
O.M.N.I.S. APEX v4.5.0-GA - Unified Asynchronous Multi-Provider LLM Cascade & Circuit Breaker Gateway
Tiers:
  1. Local Edge (Ollama / Gemma 4 guided by tools/gemma4/agent.yaml)
  2. GroqCloud API (Free tier, ultra-fast Llama 3 / Gemma)
  3. Google Gemini API (REST free tier)
  4. OpenRouter API (OpenRouter free model router)
"""

from __future__ import annotations

import logging
import os
import re
import time
from dataclasses import dataclass, field
from enum import Enum
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional

try:
    from backend.config import OmnisSettings as _OmnisSettings
except ImportError:  # pragma: no cover - stdlib fallback without pydantic
    class _OmnisSettings:  # type: ignore[no-redef]
        GEMMA4_API_BASE_URL: str = "http://host.docker.internal:11434/v1"
        GEMMA4_MODEL_NAME: str = "gemma4:e4b"
        GEMINI_MODEL: str = "gemini-3.5-flash"
        LLM_PROVIDER_MODE: str = "gemma4_local"

OmnisSettings = _OmnisSettings

try:
    import httpx
except ImportError:  # pragma: no cover
    httpx = None  # type: ignore[assignment]

try:
    from tenacity import retry, retry_if_exception_type, stop_after_attempt, wait_exponential
except ImportError:  # pragma: no cover
    def retry(*args, **kwargs):
        def decorator(fn):
            return fn
        return decorator

    def stop_after_attempt(*args, **kwargs):
        return None

    def wait_exponential(*args, **kwargs):
        return None

    def retry_if_exception_type(*args, **kwargs):
        return None

logger = logging.getLogger("omnis.llm_cascade")


def parse_retry_after_seconds(header_value: Optional[str], default: float = 15.0) -> float:
    """Extrahuje Retry-After (v sekundách) a bezpečně jej omezí do [5.0, 300.0]."""
    if not header_value:
        return min(300.0, max(5.0, float(default)))
    try:
        parsed = float(str(header_value).strip())
        if parsed > 0:
            return min(300.0, max(5.0, parsed))
    except (TypeError, ValueError):
        pass
    return min(300.0, max(5.0, float(default)))


class CircuitState(str, Enum):
    CLOSED = "CLOSED"
    OPEN = "OPEN"
    HALF_OPEN = "HALF_OPEN"


@dataclass
class ProviderCircuitBreaker:
    """Deterministický Circuit Breaker pro externí i lokální LLM poskytovatele."""

    name: str
    failure_threshold: int = 2
    recovery_timeout_seconds: float = 15.0
    clock: Callable[[], float] = time.monotonic

    state: CircuitState = CircuitState.CLOSED
    failure_count: int = 0
    opened_at: Optional[float] = None
    cooldown_until: Optional[float] = None
    last_error: Optional[str] = None
    last_status_code: Optional[int] = None
    retry_after_seconds: Optional[float] = None
    events: List[Dict[str, Any]] = field(default_factory=list)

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
        if self.state != CircuitState.OPEN:
            return 0.0
        now = self.clock()
        if self.cooldown_until is not None:
            return round(max(0.0, self.cooldown_until - now), 2)
        if self.opened_at is not None:
            return round(max(0.0, (self.opened_at + self.recovery_timeout_seconds) - now), 2)
        return 0.0

    def allow_request(self) -> bool:
        if self.state == CircuitState.CLOSED:
            return True
        if self.state == CircuitState.OPEN:
            now = self.clock()
            deadline = self.cooldown_until
            if deadline is None and self.opened_at is not None:
                deadline = self.opened_at + self.recovery_timeout_seconds
            if deadline is not None and now >= deadline:
                self.state = CircuitState.HALF_OPEN
                self.cooldown_until = None
                self._append_event("HALF_OPEN_PROBE", "Cooldown elapsed; testing recovery")
                return True
            return False
        # HALF_OPEN: povolí jeden zkušební požadavek
        return True

    def record_success(self) -> None:
        was_degraded = self.state != CircuitState.CLOSED
        self.failure_count = 0
        self.opened_at = None
        self.cooldown_until = None
        self.last_error = None
        self.last_status_code = None
        self.retry_after_seconds = None
        self.state = CircuitState.CLOSED
        if was_degraded:
            self._append_event("RECOVERED_CLOSED", "Provider recovered to CLOSED")

    def record_failure(
        self,
        error: str = "",
        status_code: Optional[int] = None,
        retry_after_seconds: Optional[float] = None,
    ) -> None:
        self.failure_count += 1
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
                min(300.0, max(5.0, float(retry_after_seconds)))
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
                "CircuitBreaker OPEN provider=%s status_code=%s failures=%s cooldown_s=%.1f",
                self.name,
                status_code,
                self.failure_count,
                effective_cooldown,
            )
        else:
            self._append_event("FAILURE_RECORDED", error or "Transient provider error", status_code=status_code)

    def snapshot(self) -> Dict[str, Any]:
        return {
            "provider": self.name,
            "state": self.state.value,
            "failure_count": self.failure_count,
            "failure_threshold": self.failure_threshold,
            "recovery_timeout_seconds": self.recovery_timeout_seconds,
            "cooldown_remaining_seconds": self.cooldown_remaining_seconds(),
            "last_status_code": self.last_status_code,
            "retry_after_seconds": self.retry_after_seconds,
            "last_error": self.last_error,
            "recent_events": list(self.events[-5:]),
        }


def load_gemma4_agent_config(config_path: Optional[Path] = None) -> Dict[str, Any]:
    """Načte konfiguraci Gemma 4 z `tools/gemma4/agent.yaml` bez tvrdé závislosti na PyYAML."""
    defaults: Dict[str, Any] = {
        "agent_name": "gemma4-patch-specialist",
        "adapter_path": "adapters/adapter_model.safetensors",
        "context_window": 8192,
        "temperature": 0.1,
    }
    target = config_path or (Path(__file__).resolve().parents[2] / "tools" / "gemma4" / "agent.yaml")
    if not target.is_file():
        return defaults

    raw_text = target.read_text(encoding="utf-8")
    name_match = re.search(r'^\s*agent_name:\s*"?([^"\n#]+)"?', raw_text, re.MULTILINE)
    adapter_match = re.search(r'^\s*adapter_path:\s*"?([^"\n#]+)"?', raw_text, re.MULTILINE)
    ctx_match = re.search(r'^\s*context_window:\s*(\d+)', raw_text, re.MULTILINE)
    temp_match = re.search(r'^\s*temperature:\s*([0-9]+(?:\.[0-9]+)?)', raw_text, re.MULTILINE)

    if name_match:
        defaults["agent_name"] = name_match.group(1).strip()
    if adapter_match:
        defaults["adapter_path"] = adapter_match.group(1).strip()
    if ctx_match:
        defaults["context_window"] = max(512, int(ctx_match.group(1)))
    if temp_match:
        defaults["temperature"] = min(2.0, max(0.0, float(temp_match.group(1))))
    return defaults


def _mask_key_preview(raw_key: str) -> str:
    cleaned = (raw_key or "").strip()
    if len(cleaned) > 10:
        return f"{cleaned[:6]}...{cleaned[-4:]}"
    return "***" if cleaned else ""


def _resolve_provider_for_model(model_id: Optional[str]) -> Optional[str]:
    cleaned = (model_id or "").strip().lower()
    if not cleaned:
        return None
    if cleaned.startswith("gemma4"):
        return "gemma4_local"
    if cleaned.startswith("llama"):
        return "groq"
    if cleaned.startswith("openrouter/"):
        return "openrouter"
    if cleaned.startswith("gemini"):
        return "gemini"
    return None


class LLMCascadeRouter:
    def __init__(self, agent_config_path: Optional[Path] = None):
        settings = OmnisSettings()
        self.gemma_config = load_gemma4_agent_config(agent_config_path)
        self.gemma_base_url = os.getenv("GEMMA4_API_BASE_URL", settings.GEMMA4_API_BASE_URL)
        self.gemma_model = os.getenv("GEMMA4_MODEL_NAME", settings.GEMMA4_MODEL_NAME)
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
        self.mode = os.getenv("LLM_PROVIDER_MODE", settings.LLM_PROVIDER_MODE).lower()
        self.breakers: Dict[str, ProviderCircuitBreaker] = {
            "gemma4_local": ProviderCircuitBreaker(name="gemma4_local"),
            "groq": ProviderCircuitBreaker(name="groq"),
            "gemini": ProviderCircuitBreaker(name="gemini"),
            "openrouter": ProviderCircuitBreaker(name="openrouter"),
        }
        self._last_http_failures: Dict[str, Dict[str, Any]] = {}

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
        if vault_config.get("gemma_base_url"):
            self.gemma_base_url = str(vault_config["gemma_base_url"]).strip()
        if vault_config.get("gemma_model"):
            self.gemma_model = str(vault_config["gemma_model"]).strip()
        if vault_config.get("gemini_model"):
            self.gemini_model = str(vault_config["gemini_model"]).strip()
        if vault_config.get("execution_model"):
            self.execution_model = str(vault_config["execution_model"]).strip()
        if vault_config.get("mode"):
            self.mode = str(vault_config["mode"]).strip().lower()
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

        for b in self.breakers.values():
            if vault_config.get("reset_breakers"):
                b.record_success()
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
        except Exception:
            pass

    def _record_http_failure_meta(self, provider: str, status_code: int, retry_after_header: Optional[str]) -> None:
        retry_after = parse_retry_after_seconds(retry_after_header) if status_code == 429 else None
        self._last_http_failures[provider] = {
            "status_code": status_code,
            "retry_after_seconds": retry_after,
        }

    def get_breaker_status(self) -> Dict[str, Any]:
        snapshots = {k: b.snapshot() for k, b in self.breakers.items()}
        tripped = [k for k, b in self.breakers.items() if b.state != CircuitState.CLOSED]
        max_cooldown = max((s["cooldown_remaining_seconds"] for s in snapshots.values()), default=0.0)
        return {
            "mode": self.mode,
            "execution_model": self.execution_model,
            "key_rotation_mode": self.key_rotation_mode,
            "pinned_key_slot": self.pinned_key_slot,
            "active_key_slot": self.active_key_slot,
            "allow_failover_on_manual": self.allow_failover_on_manual,
            "gemini_pool_size": len(self.gemini_entries) or (1 if self.gemini_key else 0),
            "degraded_mode": len(tripped) > 0,
            "tripped_providers": tripped,
            "max_cooldown_remaining_seconds": max_cooldown,
            "gemma4_agent": self.gemma_config,
            "breakers": snapshots,
        }

    @retry(
        stop=stop_after_attempt(2),
        wait=wait_exponential(multiplier=1, min=1, max=4),
        retry=retry_if_exception_type(
            (httpx.RequestError, httpx.TimeoutException) if httpx is not None else (OSError, TimeoutError)
        ),
        reraise=False,
    )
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

        async with httpx.AsyncClient(timeout=timeout) as client:
            resp = await client.post(f"{base_url.rstrip('/')}/chat/completions", json=payload, headers=headers)
            if resp.status_code == 200:
                if provider_key:
                    self._last_http_failures.pop(provider_key, None)
                data = resp.json()
                return data["choices"][0]["message"]["content"]
            if provider_key:
                self._record_http_failure_meta(provider_key, resp.status_code, resp.headers.get("Retry-After"))
            logger.warning("Provider at %s returned status %s", base_url, resp.status_code)
        return None

    @retry(
        stop=stop_after_attempt(2),
        wait=wait_exponential(multiplier=1, min=1, max=4),
        retry=retry_if_exception_type(
            (httpx.RequestError, httpx.TimeoutException) if httpx is not None else (OSError, TimeoutError)
        ),
        reraise=False,
    )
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

        formatted_contents = []
        for m in messages:
            role = "user" if m.get("role") == "user" else "model"
            formatted_contents.append({"role": role, "parts": [{"text": m.get("content", "")}]})

        payload = {
            "contents": formatted_contents,
            "generationConfig": {"temperature": float(self.gemma_config.get("temperature", 0.1))},
        }
        async with httpx.AsyncClient(timeout=timeout) as client:
            resp = await client.post(url, json=payload, headers=headers)
            if resp.status_code == 200:
                self._last_http_failures.pop("gemini", None)
                data = resp.json()
                candidates = data.get("candidates", [])
                if candidates:
                    parts = candidates[0].get("content", {}).get("parts", [])
                    if parts:
                        return parts[0].get("text", "")
            self._record_http_failure_meta("gemini", resp.status_code, resp.headers.get("Retry-After"))
            logger.warning("Gemini REST API (%s) returned status %s", model, resp.status_code)
        return None

    async def generate_completion(
        self,
        messages: List[Dict[str, str]],
        override_mode: Optional[str] = None,
        preferred_model: Optional[str] = None,
        preferred_key_slot: Optional[str] = None,
    ) -> Dict[str, Any]:
        """
        Spustí kaskádové volání LLM poskytovatelů s Circuit Breakerem,
        výběrem přesného modelu a automatickou/manuální 3-klíčovou sekvencí Gemini.
        """
        active_mode = (override_mode or self.mode).lower()
        target_model = (preferred_model or "").strip() or None
        preferred_provider = _resolve_provider_for_model(target_model)

        if preferred_key_slot and (override_mode is None or active_mode in ("gemma4_local", "all")):
            if not preferred_provider:
                preferred_provider = "gemini"

        default_order = ["gemma4_local", "groq", "gemini", "openrouter"]
        if active_mode in ("gemma4_local", "all") or not active_mode:
            tier_order = list(default_order)
            if preferred_provider in tier_order:
                tier_order.remove(preferred_provider)
                tier_order.insert(0, preferred_provider)
        elif active_mode in default_order:
            tier_order = [active_mode]
        else:
            tier_order = list(default_order)

        tiers_tried: List[str] = []
        skipped_open_breakers: List[str] = []

        for tier in tier_order:
            if tier == "gemma4_local":
                breaker = self.breakers["gemma4_local"]
                if breaker.allow_request():
                    tiers_tried.append("Tier 1 (Local Ollama / Gemma 4)")
                    gemma_model = target_model if preferred_provider == "gemma4_local" else self.gemma_model
                    try:
                        local_max_tokens = min(2048, int(self.gemma_config.get("context_window", 8192)) // 4)
                        res = await self._call_openai_compatible(
                            self.gemma_base_url,
                            "",
                            gemma_model,
                            messages,
                            timeout=10.0,
                            temperature=float(self.gemma_config.get("temperature", 0.1)),
                            max_tokens=local_max_tokens,
                            provider_key="gemma4_local",
                        )
                        if res:
                            breaker.record_success()
                            return {
                                "status": "success",
                                "provider": "Tier 1: Local Gemma 4",
                                "model_used": gemma_model,
                                "key_slot_used": "LOCAL_EDGE",
                                "agent_config": self.gemma_config,
                                "content": res,
                            }
                        meta = self._last_http_failures.pop("gemma4_local", {})
                        breaker.record_failure(
                            "Empty or non-200 response from Local Gemma 4",
                            status_code=meta.get("status_code"),
                            retry_after_seconds=meta.get("retry_after_seconds"),
                        )
                    except Exception as exc:
                        breaker.record_failure(str(exc))
                        logger.info("Tier 1 local inference failed: %s", exc)
                else:
                    skipped_open_breakers.append("gemma4_local")

            elif tier == "groq":
                if not self.groq_key:
                    continue
                breaker = self.breakers["groq"]
                if breaker.allow_request():
                    tiers_tried.append("Tier 2 (GroqCloud)")
                    groq_model = target_model if preferred_provider == "groq" else "llama-3.3-70b-versatile"
                    try:
                        res = await self._call_openai_compatible(
                            "https://api.groq.com/openai/v1",
                            self.groq_key,
                            groq_model,
                            messages,
                            timeout=12.0,
                            provider_key="groq",
                        )
                        if res:
                            breaker.record_success()
                            return {
                                "status": "success",
                                "provider": "Tier 2: GroqCloud",
                                "model_used": groq_model,
                                "key_slot_used": "GROQ_PRIMARY",
                                "content": res,
                            }
                        meta = self._last_http_failures.pop("groq", {})
                        breaker.record_failure(
                            "Empty or non-200 response from GroqCloud",
                            status_code=meta.get("status_code"),
                            retry_after_seconds=meta.get("retry_after_seconds"),
                        )
                    except Exception as exc:
                        breaker.record_failure(str(exc))
                        logger.info("Tier 2 GroqCloud failed: %s", exc)
                else:
                    skipped_open_breakers.append("groq")

            elif tier == "gemini":
                candidates = self._ordered_gemini_candidates(preferred_key_slot=preferred_key_slot)
                if not candidates:
                    continue
                breaker = self.breakers["gemini"]
                if breaker.allow_request():
                    tiers_tried.append("Tier 3 (Google Gemini Free Tier)")
                    gemini_model = target_model if preferred_provider == "gemini" else (
                        self.gemini_model or os.getenv("GEMINI_MODEL", OmnisSettings().GEMINI_MODEL)
                    )
                    last_meta: Dict[str, Any] = {}
                    last_exc: Optional[str] = None
                    for cand in candidates:
                        slot_name = cand["slot_name"]
                        raw_key = cand["raw_key"]
                        try:
                            res = await self._call_gemini_rest(
                                raw_key,
                                messages,
                                timeout=12.0,
                                model_override=gemini_model,
                            )
                            if res:
                                self.active_key_slot = slot_name
                                self.gemini_key = raw_key
                                self._sync_key_pool_slot(slot_name, success=True)
                                breaker.record_success()
                                return {
                                    "status": "success",
                                    "provider": "Tier 3: Google Gemini",
                                    "model_used": gemini_model,
                                    "key_slot_used": slot_name,
                                    "key_masked": cand.get("masked", _mask_key_preview(raw_key)),
                                    "content": res,
                                }
                            meta = self._last_http_failures.pop("gemini", {})
                            last_meta = meta
                            status_code = meta.get("status_code")
                            err_desc = f"HTTP {status_code or 'empty'} on slot {slot_name}"
                            self._sync_key_pool_slot(slot_name, success=False, error_detail=err_desc)
                            logger.warning("Gemini slot %s failed (%s); trying next slot in 3-key sequence.", slot_name, err_desc)
                        except Exception as exc:
                            last_exc = str(exc)
                            self._sync_key_pool_slot(slot_name, success=False, error_detail=last_exc)
                            logger.info("Tier 3 Gemini slot %s exception: %s", slot_name, exc)

                    breaker.record_failure(
                        last_exc or f"All {len(candidates)} Gemini key slots failed",
                        status_code=last_meta.get("status_code"),
                        retry_after_seconds=last_meta.get("retry_after_seconds"),
                    )
                else:
                    skipped_open_breakers.append("gemini")

            elif tier == "openrouter":
                if not self.openrouter_key:
                    continue
                breaker = self.breakers["openrouter"]
                if breaker.allow_request():
                    tiers_tried.append("Tier 4 (OpenRouter Free)")
                    or_model = target_model if preferred_provider == "openrouter" else "openrouter/free"
                    try:
                        res = await self._call_openai_compatible(
                            "https://openrouter.ai/api/v1",
                            self.openrouter_key,
                            or_model,
                            messages,
                            timeout=15.0,
                            provider_key="openrouter",
                        )
                        if res:
                            breaker.record_success()
                            return {
                                "status": "success",
                                "provider": "Tier 4: OpenRouter Free",
                                "model_used": or_model,
                                "key_slot_used": "OPENROUTER_PRIMARY",
                                "content": res,
                            }
                        meta = self._last_http_failures.pop("openrouter", {})
                        breaker.record_failure(
                            "Empty or non-200 response from OpenRouter",
                            status_code=meta.get("status_code"),
                            retry_after_seconds=meta.get("retry_after_seconds"),
                        )
                    except Exception as exc:
                        breaker.record_failure(str(exc))
                        logger.info("Tier 4 OpenRouter failed: %s", exc)
                else:
                    skipped_open_breakers.append("openrouter")

        breaker_status = self.get_breaker_status()
        return {
            "status": "fallback",
            "degraded_mode": True,
            "provider": "Deterministic OMNIS Sovereign Fallback",
            "tiers_tried": tiers_tried,
            "open_circuit_breakers": skipped_open_breakers,
            "breaker_status": breaker_status,
            "content": (
                "O.M.N.I.S. APEX Security Kernel: All external LLM cascade providers "
                f"(Tiers tried: {', '.join(tiers_tried) or 'NONE'}; Open breakers: {', '.join(skipped_open_breakers) or 'NONE'}) "
                "are currently unreachable or isolated. Executing local sovereign deterministic synthesis based on 8D tensor invariants."
            ),
        }


_llm_cascade_router: Optional[LLMCascadeRouter] = None


def get_llm_cascade() -> LLMCascadeRouter:
    global _llm_cascade_router
    if _llm_cascade_router is None:
        _llm_cascade_router = LLMCascadeRouter()
    return _llm_cascade_router
