"""
O.M.N.I.S. Inference Input Validation, Base64/Magic-Bytes Guard, Rate Limiter & Daily Quota Module.
[FIX-04] Chrání LLM cascade, Vision OCR a extrakci dokumentů proti DoS, Base64 bombám,
podvrženým MIME typům, nevalidovaným modelům a neomezené spotřebě tokenů.
"""

from __future__ import annotations

import asyncio
import base64
import binascii
import ipaddress
import logging
import os
import threading
import time
import uuid
from collections import defaultdict, deque
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from typing import Any, Awaitable, Callable, Deque, Dict, List, Literal, Optional, Set, Tuple, TypeVar

from fastapi import HTTPException, Request, status
from pydantic import AliasChoices, BaseModel, ConfigDict, Field, field_validator, model_validator
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from backend.config import OmnisSettings
from backend.database import is_mock_session
from backend.models import AuditLog, ModelRegistryEntry, User
from backend.security.in_memory_store import fs_list_collection, fs_set_doc

logger = logging.getLogger("omnis.rate_limit")

T = TypeVar("T")

MAX_CASCADE_MESSAGES = 40
MAX_MESSAGE_CHARS = 16000
MAX_TOTAL_CASCADE_CHARS = 48000
MAX_PROMPT_TOKENS_ESTIMATE = 12000

RETRY_AFTER_BURST_MIN_SEC = 5
RETRY_AFTER_BURST_MAX_SEC = 300
RETRY_AFTER_DAILY_MIN_SEC = 5
RETRY_AFTER_DAILY_MAX_SEC = 86400
DEFAULT_429_RETRY_AFTER_SEC = 15

ALLOWED_VISION_MIMES: Tuple[str, ...] = (
    "image/jpeg",
    "image/png",
    "image/webp",
    "image/gif",
)

ALLOWED_DOCUMENT_MIMES: Tuple[str, ...] = (
    "application/pdf",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "text/plain",
)

DEFAULT_MODEL_WHITELIST: Set[str] = {
    "gemini-3.5-flash-lite",
    "gemini-3.8-flash",
    "llama-3.3-70b-versatile",
    "openrouter/free",
}

DEFAULT_ROLE_DAILY_REQUESTS: Dict[str, int] = {
    "STANDARD_USER": 120,
    "AUDITOR": 500,
    "ADMIN_OPERATOR": 5000,
}

_DISALLOWED_TEXT_SIGNATURES: Tuple[bytes, ...] = (
    b"MZ",
    b"\x7fELF",
    b"%PDF-",
    b"\x89PNG",
    b"\xff\xd8\xff",
    b"<svg",
    b"<script",
    b"<!doctype html",
    b"<html",
)


def _is_safe_plain_text(raw_bytes: bytes) -> bool:
    if b"\x00" in raw_bytes:
        return False
    head = raw_bytes[:256].lstrip().lower()
    if any(head.startswith(sig.lower()) for sig in _DISALLOWED_TEXT_SIGNATURES):
        return False
    try:
        raw_bytes.decode("utf-8")
    except UnicodeDecodeError:
        return False
    return True


_MAGIC_VALIDATORS: Dict[str, Callable[[bytes], bool]] = {
    "image/jpeg": lambda b: b.startswith(b"\xff\xd8\xff"),
    "image/png": lambda b: b.startswith(b"\x89PNG\r\n\x1a\n"),
    "image/webp": lambda b: len(b) >= 12 and b[:4] == b"RIFF" and b[8:12] == b"WEBP",
    "image/gif": lambda b: b.startswith((b"GIF87a", b"GIF89a")),
    "application/pdf": lambda b: b.startswith(b"%PDF-"),
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document": lambda b: b.startswith(b"PK\x03\x04"),
    "text/plain": _is_safe_plain_text,
}


def get_max_upload_decoded_bytes() -> int:
    raw = os.getenv("MAX_UPLOAD_DECODED_BYTES", "").strip()
    if raw:
        return max(1024, int(raw))
    return max(1024, int(OmnisSettings().MAX_UPLOAD_DECODED_BYTES))


def get_inference_timeout_seconds() -> float:
    raw = os.getenv("INFERENCE_TIMEOUT_SECONDS", "").strip()
    if raw:
        try:
            return max(1.0, min(120.0, float(raw)))
        except ValueError:
            return 30.0
    return max(1.0, min(120.0, float(OmnisSettings().INFERENCE_TIMEOUT_SECONDS)))


def estimate_tokens(text: str) -> int:
    if not text:
        return 0
    return max(1, (len(text) + 3) // 4)


def estimate_messages_tokens(messages: List[Dict[str, str]]) -> int:
    return sum(estimate_tokens(m.get("content", "")) + 4 for m in messages)


def estimate_cost_usd(prompt_tokens: int, completion_tokens: int) -> float:
    # Konzervativní horní odhad nákladů pro gemini-3.8-flash po zdvojnásobení od 1.1.2027 ($1.50 / 1M vstup, $7.50 / 1M výstup)
    cost = (max(0, prompt_tokens) * 0.00000150) + (max(0, completion_tokens) * 0.00000750)
    return round(cost, 6)


class CascadeMessageSchema(BaseModel):
    model_config = ConfigDict(extra="forbid")

    role: Literal["system", "user", "assistant"]
    content: str = Field(..., min_length=1, max_length=MAX_MESSAGE_CHARS)

    @field_validator("content")
    @classmethod
    def _validate_non_empty_content(cls, v: str) -> str:
        cleaned = v.strip()
        if not cleaned:
            raise ValueError("Obsah zprávy nesmí být prázdný.")
        return cleaned


VALID_PROVIDER_MODES: Tuple[str, ...] = ("groq", "gemini", "openrouter", "all")
VALID_QUALITY_TIERS: Tuple[str, ...] = ("eco", "pro")


def normalize_legacy_routing_aliases(raw: Any) -> Any:
    """
    Dočasný striktně validovaný normalizátor pro sjednocení kontraktu provider_mode / quality_tier.
    Přijímá legacy pole `override_mode` a `mode`:
    - hodnoty z VALID_PROVIDER_MODES -> `provider_mode`
    - hodnoty z VALID_QUALITY_TIERS ("eco", "pro") -> `quality_tier`
    Neznámé nebo konfliktní hodnoty vyvolají ValueError (HTTP 422).
    """
    if not isinstance(raw, dict):
        return raw
    data = dict(raw)

    explicit_provider = data.get("provider_mode")
    if explicit_provider is not None:
        if not isinstance(explicit_provider, str):
            raise ValueError("Pole 'provider_mode' musí být řetězec.")
        cleaned_provider = explicit_provider.strip().lower()
        data["provider_mode"] = cleaned_provider or None
    else:
        data["provider_mode"] = None

    explicit_tier = data.get("quality_tier")
    if explicit_tier is not None:
        if not isinstance(explicit_tier, str):
            raise ValueError("Pole 'quality_tier' musí být řetězec.")
        cleaned_tier = explicit_tier.strip().lower()
        data["quality_tier"] = cleaned_tier or None
    else:
        data["quality_tier"] = None

    for legacy_field in ("override_mode", "mode"):
        if legacy_field not in data:
            continue
        legacy_raw = data.pop(legacy_field)
        if legacy_raw is None:
            continue
        if not isinstance(legacy_raw, str):
            raise ValueError(f"Pole '{legacy_field}' musí být řetězec.")
        legacy_val = legacy_raw.strip().lower()
        if not legacy_val:
            continue
        if legacy_val in VALID_PROVIDER_MODES:
            if data["provider_mode"] is not None and data["provider_mode"] != legacy_val:
                raise ValueError(
                    f"Konflikt routing parametrů: '{legacy_field}={legacy_val}' vs 'provider_mode={data['provider_mode']}'."
                )
            data["provider_mode"] = legacy_val
        elif legacy_val in VALID_QUALITY_TIERS:
            if data["quality_tier"] is not None and data["quality_tier"] != legacy_val:
                raise ValueError(
                    f"Konflikt routing parametrů: '{legacy_field}={legacy_val}' vs 'quality_tier={data['quality_tier']}'."
                )
            data["quality_tier"] = legacy_val
        else:
            raise ValueError(
                f"Neplatná hodnota '{legacy_field}={legacy_val}'. "
                f"Povolené provider_mode: {VALID_PROVIDER_MODES}; quality_tier: {VALID_QUALITY_TIERS}."
            )

    if data["provider_mode"] is None and "provider_mode" not in raw:
        data.pop("provider_mode", None)
    if data["quality_tier"] is None and "quality_tier" not in raw:
        data.pop("quality_tier", None)
    return data


class CascadeInferenceRequest(BaseModel):
    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    messages: Optional[List[CascadeMessageSchema]] = Field(
        default=None,
        min_length=1,
        max_length=MAX_CASCADE_MESSAGES,
    )
    prompt: Optional[str] = Field(default=None, min_length=1, max_length=MAX_MESSAGE_CHARS)
    provider_mode: Optional[Literal["groq", "gemini", "openrouter", "all"]] = Field(
        default=None,
    )
    quality_tier: Optional[Literal["eco", "pro"]] = None
    model: Optional[str] = Field(default=None, min_length=2, max_length=128)
    key_slot: Optional[str] = Field(default=None, min_length=2, max_length=80)
    max_tokens: Optional[int] = Field(default=None, ge=64, le=16384)
    temperature: Optional[float] = Field(default=None, ge=0.0, le=2.0)
    experience_mode: Optional[str] = Field(default=None, max_length=32)
    eco_mode: Optional[bool] = None

    @model_validator(mode="before")
    @classmethod
    def _normalize_legacy_aliases(cls, raw: Any) -> Any:
        return normalize_legacy_routing_aliases(raw)

    @property
    def mode(self) -> Optional[str]:
        return self.provider_mode

    @field_validator("model", "key_slot", "experience_mode", mode="before")
    @classmethod
    def _coerce_blank_optional_to_none(cls, v: Any) -> Any:
        # PROČ: Android klient může poslat prázdný string místo null; převod na None brání falešné chybě 422 min_length=2.
        if v is None:
            return None
        cleaned = str(v).strip()
        return cleaned or None

    @field_validator("provider_mode", "quality_tier", mode="before")
    @classmethod
    def _normalize_routing_literals(cls, v: Any) -> Any:
        if v is None:
            return None
        cleaned = str(v).strip().lower()
        return cleaned or None

    @field_validator("prompt")
    @classmethod
    def _strip_prompt(cls, v: Optional[str]) -> Optional[str]:
        if v is None:
            return None
        cleaned = v.strip()
        if not cleaned:
            raise ValueError("Hodnota nesmí být prázdná.")
        return cleaned

    @model_validator(mode="after")
    def _validate_payload_bounds(self) -> "CascadeInferenceRequest":
        if not self.messages and not self.prompt:
            raise ValueError("Musí být zadáno pole 'messages' nebo 'prompt'.")
        normalized = self.to_messages()
        total_chars = sum(len(m["content"]) for m in normalized)
        if total_chars > MAX_TOTAL_CASCADE_CHARS:
            raise ValueError(
                f"Celková délka vstupních zpráv ({total_chars} znaků) překračuje limit {MAX_TOTAL_CASCADE_CHARS}."
            )
        if estimate_messages_tokens(normalized) > MAX_PROMPT_TOKENS_ESTIMATE:
            raise ValueError(
                f"Odhadovaný počet vstupních tokenů překračuje limit {MAX_PROMPT_TOKENS_ESTIMATE}."
            )
        if self.quality_tier is None and self.eco_mode is not None:
            self.quality_tier = "eco" if self.eco_mode else "pro"
        return self

    def to_messages(self) -> List[Dict[str, str]]:
        if self.messages:
            return [{"role": m.role, "content": m.content} for m in self.messages]
        return [{"role": "user", "content": self.prompt or ""}]


async def validate_model_against_registry(
    model_id: Optional[str],
    user_role: str,
    db: AsyncSession,
) -> Optional[str]:
    """Ověří model proti serverovému `model_registry` a roli uživatele."""
    if not model_id:
        return None
    clean_model = model_id.strip()
    role_upper = str(user_role or "STANDARD_USER").upper()

    entry_allowed_roles: Optional[List[str]] = None
    found_in_registry = False

    if is_mock_session(db):
        rows = fs_list_collection("model_registry")
        matched = next((r for r in rows if r.get("model_id") == clean_model), None)
        if matched:
            found_in_registry = True
            if not matched.get("is_enabled", True):
                raise HTTPException(status_code=400, detail=f"Model '{clean_model}' je deaktivován.")
            if matched.get("is_available") is False:
                reason = str(matched.get("availability_reason") or "nedostupný u poskytovatele")
                raise HTTPException(status_code=400, detail=f"Model '{clean_model}' není dostupný ({reason}).")
            entry_allowed_roles = matched.get("allowed_roles") or matched.get("allowed_roles_json")
    else:
        res = await db.execute(select(ModelRegistryEntry).where(ModelRegistryEntry.model_id == clean_model))
        row = res.scalar_one_or_none()
        if row is not None:
            found_in_registry = True
            if not row.is_enabled:
                raise HTTPException(status_code=400, detail=f"Model '{clean_model}' je deaktivován.")
            if getattr(row, "is_available", True) is False:
                reason = str(getattr(row, "availability_reason", None) or "nedostupný u poskytovatele")
                raise HTTPException(status_code=400, detail=f"Model '{clean_model}' není dostupný ({reason}).")
            entry_allowed_roles = row.allowed_roles_json

    if found_in_registry:
        if entry_allowed_roles and role_upper != "ADMIN_OPERATOR" and role_upper not in entry_allowed_roles:
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail=f"Role '{role_upper}' nemá oprávnění použít model '{clean_model}'.",
            )
        return clean_model

    if clean_model not in DEFAULT_MODEL_WHITELIST:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail=f"Nepodporovaný nebo neregistrovaný model '{clean_model}'.",
        )
    return clean_model


def authorize_admin_key_slot(
    key_slot: Optional[str],
    current_user: User,
) -> Optional[str]:
    """Vynutí, že ruční výběr trezorového klíče (key_slot) smí provést pouze ADMIN_OPERATOR."""
    if not key_slot:
        return None
    clean_slot = key_slot.strip().upper().replace(" ", "_")
    if not clean_slot:
        return None
    role_upper = str(getattr(current_user, "role", "") or "STANDARD_USER").upper()
    if role_upper != "ADMIN_OPERATOR":
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Výběr konkrétního trezorového klíče (key_slot) je oprávněn nastavit pouze ADMIN_OPERATOR.",
        )
    return clean_slot


def _normalize_mime(mime_type: str) -> str:
    lowered = (mime_type or "").split(";", 1)[0].strip().lower()
    if lowered == "image/jpg":
        return "image/jpeg"
    return lowered


def _extract_clean_base64(raw_input: str, expected_mime: str) -> str:
    stripped = raw_input.strip()
    if stripped.startswith("data:"):
        header, sep, body = stripped.partition(",")
        if not sep or ";base64" not in header.lower():
            raise HTTPException(status_code=400, detail="Neplatná hlavička Base64 data URI.")
        uri_mime = _normalize_mime(header[5:].split(";", 1)[0])
        if uri_mime and uri_mime != expected_mime:
            raise HTTPException(
                status_code=status.HTTP_415_UNSUPPORTED_MEDIA_TYPE,
                detail=f"MIME typ v data URI ('{uri_mime}') neodpovídá deklarovanému '{expected_mime}'.",
            )
        stripped = body
    return "".join(stripped.split())


def validate_and_decode_base64_payload(
    raw_b64: str,
    declared_mime: str,
    allowed_mimes: Tuple[str, ...],
    max_decoded_bytes: Optional[int] = None,
) -> Tuple[str, bytes, str]:
    """
    [FIX-04] Zastaví Base64 bombu PŘED dekódováním, dekóduje přísným validátorem,
    zkontroluje finální velikost a ověří magic bytes proti deklarovanému MIME typu.
    Vrací (clean_base64, decoded_bytes, normalized_mime).
    """
    normalized_mime = _normalize_mime(declared_mime)
    if normalized_mime not in allowed_mimes:
        raise HTTPException(
            status_code=status.HTTP_415_UNSUPPORTED_MEDIA_TYPE,
            detail=f"Nepodporovaný MIME typ '{declared_mime}'.",
        )

    limit_bytes = max_decoded_bytes if max_decoded_bytes is not None else get_max_upload_decoded_bytes()
    clean_b64 = _extract_clean_base64(raw_b64, normalized_mime)
    if not clean_b64:
        raise HTTPException(status_code=400, detail="Prázdný Base64 payload.")

    max_b64_chars = ((limit_bytes + 2) // 3) * 4 + 4
    if len(clean_b64) > max_b64_chars:
        raise HTTPException(
            status_code=status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
            detail=f"Zakódovaný payload překračuje maximální povolený limit ({limit_bytes} B).",
        )

    try:
        decoded = base64.b64decode(clean_b64, validate=True)
    except (binascii.Error, ValueError) as exc:
        raise HTTPException(status_code=400, detail="Neplatný formát Base64 payloadu.") from exc

    if not decoded:
        raise HTTPException(status_code=400, detail="Dekódovaný payload je prázdný.")
    if len(decoded) > limit_bytes:
        raise HTTPException(
            status_code=status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
            detail=f"Dekódovaný payload ({len(decoded)} B) překračuje limit {limit_bytes} B.",
        )

    validator = _MAGIC_VALIDATORS.get(normalized_mime)
    if validator is None or not validator(decoded):
        raise HTTPException(
            status_code=status.HTTP_415_UNSUPPORTED_MEDIA_TYPE,
            detail=f"Obsah souboru neodpovídá deklarovanému MIME typu '{normalized_mime}'.",
        )
    return clean_b64, decoded, normalized_mime


def sanitize_filename(filename: Optional[str]) -> str:
    if not filename:
        return "dokument"
    base = os.path.basename(filename.replace("\\", "/")).strip()
    safe = "".join(ch for ch in base if ch.isalnum() or ch in ("-", "_", ".", " "))[:120].strip()
    return safe or "dokument"


async def run_with_timeout(coro: Awaitable[T], timeout_seconds: float, operation_name: str) -> T:
    try:
        return await asyncio.wait_for(coro, timeout=timeout_seconds)
    except asyncio.TimeoutError as exc:
        logger.warning("Timeout during %s after %.1fs", operation_name, timeout_seconds)
        raise HTTPException(
            status_code=status.HTTP_504_GATEWAY_TIMEOUT,
            detail=f"Operace '{operation_name}' překročila maximální povolený čas ({timeout_seconds:.1f}s).",
        ) from exc


def _is_trusted_proxy_ip(host: str) -> bool:
    try:
        addr = ipaddress.ip_address(host)
        return addr.is_loopback or addr.is_private
    except ValueError:
        return False


def resolve_client_ip(request: Optional[Request]) -> str:
    """
    Získá skutečnou IP klienta pouze za důvěryhodnou proxy (Caddy v Docker síti).
    PROČ: První (levá) položka v X-Forwarded-For může být podvržena klientem z internetu;
    čteme přednostně přepsané X-Real-IP nebo pravý konec řetězce (první nedůvěryhodný hop).
    """
    if request is None or request.client is None:
        return "unknown"
    direct_host = (request.client.host or "unknown").strip()
    if _is_trusted_proxy_ip(direct_host):
        real_ip = (request.headers.get("X-Real-IP") or "").strip()
        if real_ip:
            return real_ip[:64]
        forwarded = (request.headers.get("X-Forwarded-For") or "").strip()
        if forwarded:
            hops = [h.strip() for h in forwarded.split(",") if h.strip()]
            for hop in reversed(hops):
                if not _is_trusted_proxy_ip(hop):
                    return hop[:64]
            if hops:
                return hops[-1][:64]
    return direct_host[:64]


BREAKER_NOTIFY_CHANNEL = "omnis_breaker_updated"

_BREAKER_NOTIFY_EMIT_SQL = "SELECT pg_notify('omnis_breaker_updated', :payload)"
_BREAKER_LOAD_ALL_SQL = """
SELECT provider, state, failure_count, open_until_epoch,
       half_open_probe_owner, half_open_probe_until_epoch,
       last_http_status, last_error_code, retry_scope
FROM public.provider_breaker_state
"""
_BREAKER_UPSERT_SQL = """
INSERT INTO public.provider_breaker_state (
    provider, state, failure_count, open_until_epoch,
    last_http_status, last_error_code, retry_scope, updated_at
)
VALUES (
    :provider, :state, :failure_count, :open_until_epoch,
    :last_http_status, :last_error_code, :retry_scope, NOW()
)
ON CONFLICT (provider) DO UPDATE SET
    state = EXCLUDED.state,
    failure_count = EXCLUDED.failure_count,
    open_until_epoch = EXCLUDED.open_until_epoch,
    last_http_status = EXCLUDED.last_http_status,
    last_error_code = EXCLUDED.last_error_code,
    retry_scope = EXCLUDED.retry_scope,
    updated_at = NOW()
"""


class SharedProviderBreakerCache:
    """Thread-safe lokální zrcadlo `public.provider_breaker_state` synchronizované přes LISTEN/NOTIFY."""

    def __init__(self) -> None:
        self._lock = threading.RLock()
        self._states: Dict[str, Dict[str, Any]] = {}
        self._reload_count: int = 0

    def replace_all(self, rows: Dict[str, Dict[str, Any]]) -> None:
        with self._lock:
            self._states = {str(k).lower(): dict(v) for k, v in rows.items()}
            self._reload_count += 1

    def apply_notification_payload(self, payload: str) -> None:
        parts = str(payload or "").split(":", 2)
        if len(parts) < 2:
            return
        provider = parts[0].strip().lower()
        state = parts[1].strip().upper()
        if not provider or state not in ("CLOSED", "OPEN", "HALF_OPEN"):
            return
        open_until = 0.0
        if len(parts) == 3:
            try:
                open_until = float(parts[2])
            except ValueError:
                open_until = 0.0
        with self._lock:
            existing = dict(self._states.get(provider, {"provider": provider}))
            existing["provider"] = provider
            existing["state"] = state
            existing["open_until_epoch"] = open_until if open_until > 0.0 else None
            self._states[provider] = existing

    def snapshot(self) -> Dict[str, Dict[str, Any]]:
        with self._lock:
            return {k: dict(v) for k, v in self._states.items()}

    @property
    def reload_count(self) -> int:
        with self._lock:
            return self._reload_count


shared_breaker_cache = SharedProviderBreakerCache()


async def emit_breaker_updated_notify(
    db: AsyncSession,
    *,
    provider: str,
    state: str,
    open_until_epoch: Optional[float] = None,
) -> None:
    """Explicitně vyšle PostgreSQL `pg_notify('omnis_breaker_updated', ...)` pro ostatní Gunicorn workery."""
    from sqlalchemy import text as _sa_text

    clean_provider = str(provider or "").strip().lower()
    clean_state = str(state or "").strip().upper()
    if clean_state not in ("CLOSED", "OPEN", "HALF_OPEN"):
        raise ValueError(f"Neplatný stav jističe: {clean_state!r}")
    payload = f"{clean_provider}:{clean_state}:{open_until_epoch if open_until_epoch is not None else 0}"
    await db.execute(_sa_text(_BREAKER_NOTIFY_EMIT_SQL), {"payload": payload})


async def persist_shared_breaker_state(
    db: AsyncSession,
    *,
    provider: str,
    state: str,
    failure_count: int = 0,
    open_until_epoch: Optional[float] = None,
    last_http_status: Optional[int] = None,
    last_error_code: Optional[str] = None,
    retry_scope: Optional[str] = None,
    emit_explicit_notify: bool = False,
) -> None:
    """Atomicky zapíše stav jističe do PG17.

    Stav zapojení: `IMPLEMENTED_UNWIRED` (není voláno z `backend/app/llm_cascade.py`).
    Výchozí `emit_explicit_notify=False` zabraňuje zdvojenému NOTIFY, protože trigger
    `trg_provider_breaker_notify` (migrace `0006_rate_limit_and_breaker`) už vysílá
    `pg_notify('omnis_breaker_updated', ...)` při každém INSERT/UPDATE.
    """
    from sqlalchemy import text as _sa_text

    clean_provider = str(provider or "").strip().lower()
    clean_state = str(state or "").strip().upper()
    await db.execute(
        _sa_text(_BREAKER_UPSERT_SQL),
        {
            "provider": clean_provider,
            "state": clean_state,
            "failure_count": max(0, int(failure_count)),
            "open_until_epoch": float(open_until_epoch) if open_until_epoch is not None else None,
            "last_http_status": int(last_http_status) if last_http_status is not None else None,
            "last_error_code": (last_error_code[:64] if last_error_code else None),
            "retry_scope": (retry_scope if retry_scope in ("BURST", "DAILY_QUOTA") else None),
        },
    )
    if emit_explicit_notify:
        await emit_breaker_updated_notify(
            db,
            provider=clean_provider,
            state=clean_state,
            open_until_epoch=open_until_epoch,
        )
    await db.commit()


async def reload_provider_breaker_state_from_conn(conn: Any, cache: SharedProviderBreakerCache = shared_breaker_cache) -> Dict[str, Dict[str, Any]]:
    """Načte kompletní obsah `public.provider_breaker_state` přes raw asyncpg spojení (povinné po reconnectu!)."""
    rows = await conn.fetch(
        "SELECT provider, state, failure_count, open_until_epoch, "
        "half_open_probe_owner, half_open_probe_until_epoch, "
        "last_http_status, last_error_code, retry_scope "
        "FROM public.provider_breaker_state"
    )
    loaded: Dict[str, Dict[str, Any]] = {}
    for row in rows:
        prov = str(row["provider"]).lower()
        loaded[prov] = {
            "provider": prov,
            "state": str(row["state"]).upper(),
            "failure_count": int(row["failure_count"] or 0),
            "open_until_epoch": float(row["open_until_epoch"]) if row["open_until_epoch"] is not None else None,
            "half_open_probe_owner": row["half_open_probe_owner"],
            "half_open_probe_until_epoch": (
                float(row["half_open_probe_until_epoch"]) if row["half_open_probe_until_epoch"] is not None else None
            ),
            "last_http_status": row["last_http_status"],
            "last_error_code": row["last_error_code"],
            "retry_scope": row["retry_scope"],
        }
    cache.replace_all(loaded)
    return loaded


async def listen_provider_breaker_updates(
    dsn: str,
    *,
    stop_event: asyncio.Event,
    cache: SharedProviderBreakerCache = shared_breaker_cache,
    reconnect_backoff_sec: float = 2.0,
    connect_fn: Optional[Any] = None,
) -> None:
    """
    Asynchronní `LISTEN omnis_breaker_updated` listener pro synchronizaci mezi Gunicorn workery.
    Po KAŽDÉM připojení i znovupřipojení provede povinný plný reload `public.provider_breaker_state`.
    """
    import asyncio as _asyncio

    from backend.pg_ssl import build_pg_ssl_context

    raw_dsn = str(dsn or "").replace("postgresql+asyncpg://", "postgresql://", 1)
    ssl_ctx = build_pg_ssl_context(raw_dsn)

    async def _default_connect() -> Any:
        import asyncpg  # type: ignore

        return await asyncpg.connect(raw_dsn, ssl=ssl_ctx)

    opener = connect_fn or _default_connect

    def _on_notify(_conn: Any, _pid: int, channel: str, payload: str) -> None:
        if channel == BREAKER_NOTIFY_CHANNEL:
            cache.apply_notification_payload(payload)

    while not stop_event.is_set():
        conn = None
        try:
            conn = await opener()
            await conn.add_listener(BREAKER_NOTIFY_CHANNEL, _on_notify)
            # Povinný plný reload ihned po připojení / znovupřipojení, aby se neztratily notifikace během výpadku.
            await reload_provider_breaker_state_from_conn(conn, cache=cache)
            await stop_event.wait()
        except _asyncio.CancelledError:
            raise
        except Exception as exc:
            logger.warning("LISTEN %s disconnected (%s); retrying in %.1fs", BREAKER_NOTIFY_CHANNEL, exc, reconnect_backoff_sec)
            try:
                await _asyncio.wait_for(stop_event.wait(), timeout=max(0.2, float(reconnect_backoff_sec)))
            except _asyncio.TimeoutError:
                continue
        finally:
            if conn is not None:
                try:
                    await conn.remove_listener(BREAKER_NOTIFY_CHANNEL, _on_notify)
                except Exception as rem_err:
                    logger.debug("remove_listener cleanup skipped: %s", rem_err)
                try:
                    await conn.close()
                except Exception as close_err:
                    logger.debug("LISTEN connection close skipped: %s", close_err)


_BURST_UPSERT_SQL = """
INSERT INTO public.rate_limit_burst_buckets
    (bucket_key, window_start_epoch, hit_count, expires_at, updated_at)
VALUES
    (:bucket_key, :window_start, 1, to_timestamp(:expires_epoch), NOW())
ON CONFLICT (bucket_key, window_start_epoch) DO UPDATE SET
    hit_count = rate_limit_burst_buckets.hit_count + 1,
    expires_at = GREATEST(rate_limit_burst_buckets.expires_at, EXCLUDED.expires_at),
    updated_at = NOW()
RETURNING hit_count
"""

_DAILY_QUOTA_READ_SQL = """
SELECT requests_count, total_tokens_used, cost_usd
FROM public.daily_quota_usage
WHERE user_id = :user_id AND usage_date_utc = :usage_date
FOR UPDATE
"""

_DAILY_QUOTA_ENSURE_SQL = """
INSERT INTO public.daily_quota_usage
    (user_id, usage_date_utc, requests_count, prompt_tokens_used, completion_tokens_used, total_tokens_used, cost_usd, blocked_429_count, updated_at)
VALUES
    (:user_id, :usage_date, 0, 0, 0, 0, 0.000000, 0, NOW())
ON CONFLICT (user_id, usage_date_utc) DO NOTHING
"""

_DAILY_QUOTA_BLOCK_SQL = """
UPDATE public.daily_quota_usage
SET blocked_429_count = blocked_429_count + 1, updated_at = NOW()
WHERE user_id = :user_id AND usage_date_utc = :usage_date
"""

_DAILY_QUOTA_CONSUME_SQL = """
INSERT INTO public.daily_quota_usage
    (user_id, usage_date_utc, requests_count, prompt_tokens_used, completion_tokens_used, total_tokens_used, cost_usd, blocked_429_count, updated_at)
VALUES
    (:user_id, :usage_date, 1, :prompt_tokens, :completion_tokens, :total_tokens, :cost_usd, 0, NOW())
ON CONFLICT (user_id, usage_date_utc) DO UPDATE SET
    requests_count = daily_quota_usage.requests_count + 1,
    prompt_tokens_used = daily_quota_usage.prompt_tokens_used + EXCLUDED.prompt_tokens_used,
    completion_tokens_used = daily_quota_usage.completion_tokens_used + EXCLUDED.completion_tokens_used,
    total_tokens_used = daily_quota_usage.total_tokens_used + EXCLUDED.total_tokens_used,
    cost_usd = daily_quota_usage.cost_usd + EXCLUDED.cost_usd,
    updated_at = NOW()
RETURNING requests_count, total_tokens_used, cost_usd
"""


@dataclass
class RateLimitTicket:
    limit: int
    remaining: int
    daily_tokens_remaining: int
    persistence_mode: str = "POSTGRESQL_ATOMIC"
    retry_scope: Optional[str] = None


@dataclass
class _DailyUserUsage:
    day_key: str
    requests: int = 0
    tokens: int = 0
    cost_usd: float = 0.0


class InferenceRateLimiter:
    """
    Víceprocesový rate limiter bez in-memory SPOF v ENV=production.
    - BURST okna (60 s): atomický UPSERT do UNLOGGED `public.rate_limit_burst_buckets`.
    - Denní kvóty a billing: atomický UPSERT do běžné LOGGED `public.daily_quota_usage`.
    - V ENV=production při absenci/selhání PostgreSQL vždy vyhodí `DatabaseUnavailableError` (HTTP 503).
    """

    def __init__(self) -> None:
        self._lock = threading.RLock()
        self._user_windows: Dict[str, Deque[float]] = defaultdict(deque)
        self._ip_windows: Dict[str, Deque[float]] = defaultdict(deque)
        self._daily_usage: Dict[str, _DailyUserUsage] = {}
        self._last_persistence_mode: str = "POSTGRESQL_ATOMIC"

    def reset(self) -> None:
        with self._lock:
            self._user_windows.clear()
            self._ip_windows.clear()
            self._daily_usage.clear()

    def _current_limits(self, user_role: str) -> Tuple[int, int, int, int, float]:
        settings = OmnisSettings()
        user_rpm = max(1, int(os.getenv("RATE_LIMIT_REQUESTS_PER_MINUTE", str(settings.RATE_LIMIT_REQUESTS_PER_MINUTE))))
        ip_default = max(settings.RATE_LIMIT_IP_REQUESTS_PER_MINUTE, user_rpm * 2)
        ip_rpm = max(1, int(os.getenv("RATE_LIMIT_IP_REQUESTS_PER_MINUTE", str(ip_default))))
        daily_tokens = max(100, int(os.getenv("RATE_LIMIT_DAILY_TOKENS", str(settings.RATE_LIMIT_DAILY_TOKENS))))
        default_reqs = DEFAULT_ROLE_DAILY_REQUESTS.get(user_role.upper(), settings.RATE_LIMIT_DAILY_REQUESTS)
        daily_requests = max(1, int(os.getenv("RATE_LIMIT_DAILY_REQUESTS", str(default_reqs))))
        daily_cost = max(0.01, float(os.getenv("RATE_LIMIT_DAILY_COST_USD", str(settings.RATE_LIMIT_DAILY_COST_USD))))
        return user_rpm, ip_rpm, daily_tokens, daily_requests, daily_cost

    def _prune_window(self, window: Deque[float], now: float) -> None:
        cutoff = now - 60.0
        while window and window[0] <= cutoff:
            window.popleft()

    def _get_or_rotate_daily(self, user_id: str, today: str) -> _DailyUserUsage:
        usage = self._daily_usage.get(user_id)
        if usage is None or usage.day_key != today:
            usage = _DailyUserUsage(day_key=today)
            self._daily_usage[user_id] = usage
        return usage

    def _seconds_until_utc_midnight(self, now_utc: Optional[datetime] = None) -> int:
        current = now_utc or datetime.now(timezone.utc)
        next_midnight = (current + timedelta(days=1)).replace(hour=0, minute=0, second=0, microsecond=0)
        delta = int((next_midnight - current).total_seconds())
        return max(RETRY_AFTER_DAILY_MIN_SEC, min(RETRY_AFTER_DAILY_MAX_SEC, delta))

    def _resolve_dialect(self, db: AsyncSession) -> str:
        bind = getattr(db, "bind", None)
        if bind is None and hasattr(db, "get_bind"):
            try:
                bind = db.get_bind()
            except Exception:
                bind = None
        return str(getattr(getattr(bind, "dialect", None), "name", "") or "").lower()

    async def _increment_burst_bucket_pg(
        self,
        db: AsyncSession,
        *,
        bucket_key: str,
        window_start: int,
        expires_epoch: int,
    ) -> int:
        from sqlalchemy import text as _sa_text

        row = (
            await db.execute(
                _sa_text(_BURST_UPSERT_SQL),
                {
                    "bucket_key": bucket_key[:160],
                    "window_start": int(window_start),
                    "expires_epoch": int(expires_epoch),
                },
            )
        ).fetchone()
        return int(row[0]) if row else 1

    async def _check_and_reserve_with_pg(
        self,
        db: AsyncSession,
        *,
        user_id: str,
        client_ip: str,
        scope: str,
        estimated_input_tokens: int,
        user_rpm: int,
        ip_rpm: int,
        daily_tokens: int,
        daily_requests: int,
        daily_cost: float,
        now_utc: datetime,
    ) -> RateLimitTicket:
        from sqlalchemy import text as _sa_text
        from backend.database import DatabaseUnavailableError

        now_epoch = int(now_utc.timestamp())
        window_start = (now_epoch // 60) * 60
        expires_epoch = window_start + 120
        burst_retry_after = max(
            RETRY_AFTER_BURST_MIN_SEC,
            min(RETRY_AFTER_BURST_MAX_SEC, 60 - (now_epoch - window_start)),
        )
        midnight_retry = self._seconds_until_utc_midnight(now_utc)
        today_utc = now_utc.date()

        try:
            u_hits = await self._increment_burst_bucket_pg(
                db,
                bucket_key=f"user:{scope}:{user_id}",
                window_start=window_start,
                expires_epoch=expires_epoch,
            )
            if u_hits > user_rpm:
                await db.commit()
                raise HTTPException(
                    status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                    detail="Překročen rychlostní limit uživatele (requests/min).",
                    headers={
                        "Retry-After": str(burst_retry_after),
                        "X-Omnis-Retry-Scope": "BURST",
                        "X-RateLimit-Limit": str(user_rpm),
                        "X-RateLimit-Remaining": "0",
                    },
                )

            ip_hits = await self._increment_burst_bucket_pg(
                db,
                bucket_key=f"ip:{scope}:{client_ip}",
                window_start=window_start,
                expires_epoch=expires_epoch,
            )
            if ip_hits > ip_rpm:
                await db.commit()
                raise HTTPException(
                    status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                    detail="Překročen rychlostní limit z klientské IP adresy.",
                    headers={
                        "Retry-After": str(burst_retry_after),
                        "X-Omnis-Retry-Scope": "BURST",
                        "X-RateLimit-Limit": str(ip_rpm),
                        "X-RateLimit-Remaining": "0",
                    },
                )

            await db.execute(
                _sa_text(_DAILY_QUOTA_ENSURE_SQL),
                {"user_id": user_id, "usage_date": today_utc},
            )
            cur = (
                await db.execute(
                    _sa_text(_DAILY_QUOTA_READ_SQL),
                    {"user_id": user_id, "usage_date": today_utc},
                )
            ).fetchone()
            cur_requests = int(cur[0] or 0) if cur else 0
            cur_tokens = int(cur[1] or 0) if cur else 0
            cur_cost = float(cur[2] or 0.0) if cur else 0.0

            if cur_requests >= daily_requests:
                await db.execute(
                    _sa_text(_DAILY_QUOTA_BLOCK_SQL),
                    {"user_id": user_id, "usage_date": today_utc},
                )
                await db.commit()
                raise HTTPException(
                    status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                    detail="Denní kvóta požadavků uživatele byla vyčerpána.",
                    headers={
                        "Retry-After": str(midnight_retry),
                        "X-Omnis-Retry-Scope": "DAILY_QUOTA",
                        "X-RateLimit-Limit": str(daily_requests),
                        "X-RateLimit-Remaining": "0",
                    },
                )
            if (cur_tokens + max(0, estimated_input_tokens)) > daily_tokens:
                await db.execute(
                    _sa_text(_DAILY_QUOTA_BLOCK_SQL),
                    {"user_id": user_id, "usage_date": today_utc},
                )
                await db.commit()
                raise HTTPException(
                    status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                    detail="Denní kvóta tokenů uživatele byla vyčerpána.",
                    headers={
                        "Retry-After": str(midnight_retry),
                        "X-Omnis-Retry-Scope": "DAILY_QUOTA",
                        "X-RateLimit-Limit": str(daily_tokens),
                        "X-RateLimit-Remaining": "0",
                    },
                )
            if cur_cost >= daily_cost:
                await db.execute(
                    _sa_text(_DAILY_QUOTA_BLOCK_SQL),
                    {"user_id": user_id, "usage_date": today_utc},
                )
                await db.commit()
                raise HTTPException(
                    status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                    detail="Denní finanční limit spotřeby uživatele byl vyčerpán.",
                    headers={
                        "Retry-After": str(midnight_retry),
                        "X-Omnis-Retry-Scope": "DAILY_QUOTA",
                        "X-RateLimit-Limit": "1",
                        "X-RateLimit-Remaining": "0",
                    },
                )

            await db.commit()
            self._last_persistence_mode = "POSTGRESQL_ATOMIC"
            return RateLimitTicket(
                limit=user_rpm,
                remaining=max(0, user_rpm - u_hits),
                daily_tokens_remaining=max(0, daily_tokens - cur_tokens),
                persistence_mode="POSTGRESQL_ATOMIC",
            )
        except (HTTPException, asyncio.CancelledError):
            raise
        except Exception as exc:
            try:
                await db.rollback()
            except Exception as rb_exc:
                logger.warning("Rate limit rollback selhal: %s", rb_exc)
            raise DatabaseUnavailableError(
                f"PostgreSQL rate-limit úložiště je nedostupné (fail-closed): {exc}"
            ) from exc

    async def check_and_reserve(
        self,
        *,
        request: Optional[Request],
        user: User,
        estimated_input_tokens: int,
        scope: str = "inference",
        db: Optional[AsyncSession] = None,
    ) -> RateLimitTicket:
        from backend import database as db_module
        from backend.config import is_production_env
        from backend.database import DatabaseUnavailableError

        user_id = str(user.id)
        client_ip = resolve_client_ip(request)
        now_utc = datetime.now(timezone.utc)
        user_rpm, ip_rpm, daily_tokens, daily_requests, daily_cost = self._current_limits(
            str(user.role or "STANDARD_USER")
        )

        active_db = db
        owns_session = False
        if active_db is None and is_production_env():
            if (
                db_module.async_session_factory is None
                or isinstance(db_module.async_session_factory, db_module._NullSessionFactory)
            ):
                raise DatabaseUnavailableError(
                    "Sdílený PostgreSQL rate limiter není inicializován v ENV=production."
                )
            async with db_module.async_session_factory() as own_db:
                owns_session = True
                return await self._check_and_reserve_with_pg(
                    own_db,
                    user_id=user_id,
                    client_ip=client_ip,
                    scope=scope,
                    estimated_input_tokens=estimated_input_tokens,
                    user_rpm=user_rpm,
                    ip_rpm=ip_rpm,
                    daily_tokens=daily_tokens,
                    daily_requests=daily_requests,
                    daily_cost=daily_cost,
                    now_utc=now_utc,
                )

        if active_db is not None and not is_mock_session(active_db):
            dialect = self._resolve_dialect(active_db)
            if dialect == "postgresql":
                return await self._check_and_reserve_with_pg(
                    active_db,
                    user_id=user_id,
                    client_ip=client_ip,
                    scope=scope,
                    estimated_input_tokens=estimated_input_tokens,
                    user_rpm=user_rpm,
                    ip_rpm=ip_rpm,
                    daily_tokens=daily_tokens,
                    daily_requests=daily_requests,
                    daily_cost=daily_cost,
                    now_utc=now_utc,
                )
            if is_production_env() and not owns_session:
                raise DatabaseUnavailableError(
                    "V ENV=production vyžaduje InferenceRateLimiter PostgreSQL dialekt."
                )

        if is_production_env():
            raise DatabaseUnavailableError(
                "In-memory rate limiter je v ENV=production zakázán (použijte PostgreSQL 17)."
            )

        # Pouze pro lokální single-process unit testy / vývoj bez PostgreSQL
        now = time.monotonic()
        today = now_utc.strftime("%Y-%m-%d")
        midnight_retry = self._seconds_until_utc_midnight(now_utc)
        self._last_persistence_mode = "IN_MEMORY_DEV_ONLY"

        with self._lock:
            u_win = self._user_windows[f"{scope}:{user_id}"]
            ip_win = self._ip_windows[f"{scope}:{client_ip}"]
            self._prune_window(u_win, now)
            self._prune_window(ip_win, now)

            if len(u_win) >= user_rpm:
                retry_after = max(RETRY_AFTER_BURST_MIN_SEC, min(RETRY_AFTER_BURST_MAX_SEC, int(60.0 - (now - u_win[0]))))
                raise HTTPException(
                    status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                    detail="Překročen rychlostní limit uživatele (requests/min).",
                    headers={
                        "Retry-After": str(retry_after),
                        "X-Omnis-Retry-Scope": "BURST",
                        "X-RateLimit-Limit": str(user_rpm),
                        "X-RateLimit-Remaining": "0",
                    },
                )

            if len(ip_win) >= ip_rpm:
                retry_after = max(RETRY_AFTER_BURST_MIN_SEC, min(RETRY_AFTER_BURST_MAX_SEC, int(60.0 - (now - ip_win[0]))))
                raise HTTPException(
                    status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                    detail="Překročen rychlostní limit z klientské IP adresy.",
                    headers={
                        "Retry-After": str(retry_after),
                        "X-Omnis-Retry-Scope": "BURST",
                        "X-RateLimit-Limit": str(ip_rpm),
                        "X-RateLimit-Remaining": "0",
                    },
                )

            usage = self._get_or_rotate_daily(user_id, today)
            if usage.requests >= daily_requests:
                raise HTTPException(
                    status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                    detail="Denní kvóta požadavků uživatele byla vyčerpána.",
                    headers={
                        "Retry-After": str(midnight_retry),
                        "X-Omnis-Retry-Scope": "DAILY_QUOTA",
                        "X-RateLimit-Limit": str(daily_requests),
                        "X-RateLimit-Remaining": "0",
                    },
                )
            if (usage.tokens + max(0, estimated_input_tokens)) > daily_tokens:
                raise HTTPException(
                    status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                    detail="Denní kvóta tokenů uživatele byla vyčerpána.",
                    headers={
                        "Retry-After": str(midnight_retry),
                        "X-Omnis-Retry-Scope": "DAILY_QUOTA",
                        "X-RateLimit-Limit": str(daily_tokens),
                        "X-RateLimit-Remaining": "0",
                    },
                )
            if usage.cost_usd >= daily_cost:
                raise HTTPException(
                    status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                    detail="Denní finanční limit spotřeby uživatele byl vyčerpán.",
                    headers={
                        "Retry-After": str(midnight_retry),
                        "X-Omnis-Retry-Scope": "DAILY_QUOTA",
                        "X-RateLimit-Limit": "1",
                        "X-RateLimit-Remaining": "0",
                    },
                )

            u_win.append(now)
            ip_win.append(now)
            return RateLimitTicket(
                limit=user_rpm,
                remaining=max(0, user_rpm - len(u_win)),
                daily_tokens_remaining=max(0, daily_tokens - usage.tokens),
                persistence_mode="IN_MEMORY_DEV_ONLY",
            )

    async def record_usage_and_audit(
        self,
        *,
        user: User,
        db: Optional[AsyncSession],
        endpoint: str,
        model_used: str,
        prompt_tokens: int,
        completion_tokens: int,
    ) -> Dict[str, Any]:
        from sqlalchemy import text as _sa_text
        from backend.config import is_production_env
        from backend.database import DatabaseUnavailableError

        user_id = str(user.id)
        now_utc = datetime.now(timezone.utc)
        today_str = now_utc.strftime("%Y-%m-%d")
        today_utc = now_utc.date()
        added_tokens = max(0, prompt_tokens) + max(0, completion_tokens)
        added_cost = estimate_cost_usd(prompt_tokens, completion_tokens)

        daily_reqs = 0
        daily_toks = 0
        daily_cost_val = 0.0
        persistence_mode = "IN_MEMORY_DEV_ONLY"

        if db is not None and not is_mock_session(db) and self._resolve_dialect(db) == "postgresql":
            try:
                upd = (
                    await db.execute(
                        _sa_text(_DAILY_QUOTA_CONSUME_SQL),
                        {
                            "user_id": user_id,
                            "usage_date": today_utc,
                            "prompt_tokens": max(0, prompt_tokens),
                            "completion_tokens": max(0, completion_tokens),
                            "total_tokens": added_tokens,
                            "cost_usd": added_cost,
                        },
                    )
                ).fetchone()
                daily_reqs = int(upd[0]) if upd else 1
                daily_toks = int(upd[1]) if upd else added_tokens
                daily_cost_val = round(float(upd[2]), 6) if upd else added_cost
                persistence_mode = "POSTGRESQL_ATOMIC"
                self._last_persistence_mode = persistence_mode
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                try:
                    await db.rollback()
                except Exception as rb_exc:
                    logger.warning("Daily quota rollback selhal: %s", rb_exc)
                if is_production_env():
                    raise DatabaseUnavailableError(
                        f"Zápis denní kvóty do PostgreSQL selhal: {exc}"
                    ) from exc
                logger.warning("PG daily_quota_usage fallback (dev only): %s", exc)

        if persistence_mode != "POSTGRESQL_ATOMIC":
            if is_production_env():
                raise DatabaseUnavailableError(
                    "V ENV=production musí record_usage_and_audit zapisovat do PostgreSQL `daily_quota_usage`."
                )
            with self._lock:
                usage = self._get_or_rotate_daily(user_id, today_str)
                usage.requests += 1
                usage.tokens += added_tokens
                usage.cost_usd = round(usage.cost_usd + added_cost, 6)
                daily_reqs = usage.requests
                daily_toks = usage.tokens
                daily_cost_val = usage.cost_usd

        snapshot = {
            "user_id": user_id,
            "endpoint": endpoint,
            "model": model_used,
            "prompt_tokens": prompt_tokens,
            "completion_tokens": completion_tokens,
            "added_tokens": added_tokens,
            "cost_usd": added_cost,
            "daily_requests": daily_reqs,
            "daily_tokens": daily_toks,
            "daily_cost_usd": daily_cost_val,
            "persistence_mode": persistence_mode,
        }

        if db is not None:
            # PROČ (GDPR minimalizace): Neukládat surový e-mail do provozního audit_logs záznamu.
            import hashlib as _hashlib

            actor = f"sha256:{_hashlib.sha256(user_id.encode('utf-8')).hexdigest()[:16]}"
            if is_mock_session(db):
                fs_set_doc(
                    "audit_logs",
                    str(uuid.uuid4()),
                    {
                        "actor_email": actor,
                        "target_email": endpoint,
                        "action": "INFERENCE_USAGE",
                        "details": snapshot,
                        "created_at": now_utc.isoformat(),
                    },
                    merge=False,
                )
            else:
                try:
                    db.add(
                        AuditLog(
                            actor_email=actor,
                            target_email=endpoint,
                            action="INFERENCE_USAGE",
                            details=snapshot,
                        )
                    )
                    await db.commit()
                except asyncio.CancelledError:
                    raise
                except Exception as exc:
                    logger.warning("AuditLog zápis pro INFERENCE_USAGE selhal: %s", exc)
                    try:
                        await db.rollback()
                    except Exception as rb_exc:
                        logger.warning("AuditLog rollback selhal: %s", rb_exc)
        return snapshot

    def local_quota_snapshot(self, user: User) -> Dict[str, Any]:
        """Vrací stav kvóty a režim perzistence (`POSTGRESQL_ATOMIC` v produkci)."""
        user_id = str(getattr(user, "id", "") or "anonymous")
        role = str(getattr(user, "role", "") or "STANDARD_USER").upper()
        now_utc = datetime.now(timezone.utc)
        today = now_utc.strftime("%Y-%m-%d")
        _u_rpm, _ip_rpm, daily_tokens, daily_requests, daily_cost = self._current_limits(role)
        with self._lock:
            usage = self._get_or_rotate_daily(user_id, today)
            req_used = int(usage.requests)
            tok_used = int(usage.tokens)
            cost_used = float(usage.cost_usd)
            mode = self._last_persistence_mode
        return {
            "requests_used": req_used,
            "requests_limit": int(daily_requests),
            "tokens_used": tok_used,
            "tokens_limit": int(daily_tokens),
            "cost_usd_used": round(cost_used, 6),
            "cost_usd_limit": float(daily_cost),
            "persistence_mode": mode,
            "resets_on_restart": mode != "POSTGRESQL_ATOMIC",
            "window_reset_utc_seconds": self._seconds_until_utc_midnight(now_utc),
        }


rate_limiter = InferenceRateLimiter()


def reset_rate_limiter_for_tests() -> None:
    rate_limiter.reset()


async def check_and_consume_persistent_quota(
    db: AsyncSession,
    *,
    user_id: str,
    role: str,
    estimated_tokens: int,
    completion_tokens: int = 0,
) -> Dict[str, Any]:
    """
    Perzistentní denní kvóta nad tabulkami `user_quota_policies` a `user_quota_usage_daily`.
    Používá atomický `INSERT ... ON CONFLICT (user_id, usage_date_utc) DO UPDATE` a vrací
    hlavičky `X-RateLimit-Limit`, `X-RateLimit-Remaining` a dynamický UTC půlnoční `Retry-After` (5..86400 s).
    V ENV=production nikdy tiše nespadne do in-memory mocku.
    """
    from sqlalchemy import text as _sa_text
    from backend.config import is_production_env
    from backend.database import DatabaseUnavailableError
    from backend.models_iam import UserQuotaPolicy, UserQuotaUsageDaily
    from backend.schemas.iam import DEFAULT_ROLE_DAILY_TOKEN_BUDGETS, DEFAULT_ROLE_RPM_LIMITS

    if is_mock_session(db):
        if is_production_env():
            raise DatabaseUnavailableError(
                "Perzistentní kvóta vyžaduje aktivní SQL databázi v ENV=production."
            )
        raise DatabaseUnavailableError("Mock session nepodporuje perzistentní denní kvótu.")

    now_utc = datetime.now(timezone.utc)
    today_utc = now_utc.date()
    retry_after = rate_limiter._seconds_until_utc_midnight(now_utc)
    role_key = str(role or "STANDARD_USER").strip().upper()
    default_rpm = DEFAULT_ROLE_RPM_LIMITS.get(role_key, 20)
    default_budget = DEFAULT_ROLE_DAILY_TOKEN_BUDGETS.get(role_key, 200_000)

    policy = (
        await db.execute(select(UserQuotaPolicy).where(UserQuotaPolicy.user_id == str(user_id)))
    ).scalar_one_or_none()
    policy_exp = None
    if policy is not None and policy.boost_expires_at is not None:
        policy_exp = (
            policy.boost_expires_at
            if policy.boost_expires_at.tzinfo
            else policy.boost_expires_at.replace(tzinfo=timezone.utc)
        )
    policy_active = policy is not None and (policy_exp is None or policy_exp > now_utc)
    daily_budget = (
        int(policy.daily_token_budget)
        if (policy_active and policy is not None and policy.daily_token_budget is not None)
        else default_budget
    )
    rpm_limit = (
        int(policy.rpm_limit)
        if (policy_active and policy is not None and policy.rpm_limit is not None)
        else default_rpm
    )

    prompt_add = max(0, int(estimated_tokens))
    completion_add = max(0, int(completion_tokens))
    total_add = prompt_add + completion_add

    bind = getattr(db, "bind", None)
    if bind is None and hasattr(db, "get_bind"):
        try:
            bind = db.get_bind()
        except Exception:
            bind = None
    dialect_name = getattr(getattr(bind, "dialect", None), "name", "")

    # Zajistíme existenci denního řádku bez race condition
    if dialect_name == "postgresql":
        await db.execute(
            _sa_text(
                """
                INSERT INTO public.user_quota_usage_daily
                    (user_id, usage_date_utc, requests_count, prompt_tokens_used, completion_tokens_used, total_tokens_used, blocked_429_count, updated_at)
                VALUES
                    (:user_id, :usage_date, 0, 0, 0, 0, 0, now())
                ON CONFLICT (user_id, usage_date_utc) DO NOTHING
                """
            ),
            {"user_id": str(user_id), "usage_date": today_utc},
        )
        cur_row = (
            await db.execute(
                _sa_text(
                    """
                    SELECT requests_count, total_tokens_used
                    FROM public.user_quota_usage_daily
                    WHERE user_id = :user_id AND usage_date_utc = :usage_date
                    FOR UPDATE
                    """
                ),
                {"user_id": str(user_id), "usage_date": today_utc},
            )
        ).fetchone()
        current_total = int(cur_row[1] or 0) if cur_row else 0
    else:
        usage = (
            await db.execute(
                select(UserQuotaUsageDaily).where(
                    UserQuotaUsageDaily.user_id == str(user_id),
                    UserQuotaUsageDaily.usage_date_utc == today_utc,
                )
            )
        ).scalar_one_or_none()
        if usage is None:
            usage = UserQuotaUsageDaily(
                user_id=str(user_id),
                usage_date_utc=today_utc,
                requests_count=0,
                prompt_tokens_used=0,
                completion_tokens_used=0,
                total_tokens_used=0,
                blocked_429_count=0,
                updated_at=now_utc,
            )
            db.add(usage)
            await db.flush()
        current_total = int(usage.total_tokens_used or 0)

    if rpm_limit <= 0 or daily_budget <= 0 or (current_total + total_add) > daily_budget:
        if dialect_name == "postgresql":
            await db.execute(
                _sa_text(
                    """
                    UPDATE public.user_quota_usage_daily
                    SET blocked_429_count = blocked_429_count + 1, updated_at = now()
                    WHERE user_id = :user_id AND usage_date_utc = :usage_date
                    """
                ),
                {"user_id": str(user_id), "usage_date": today_utc},
            )
        else:
            usage.blocked_429_count = int(usage.blocked_429_count or 0) + 1
            usage.updated_at = now_utc
        await db.commit()
        effective_limit_hdr = 0 if rpm_limit <= 0 else daily_budget
        raise HTTPException(
            status_code=status.HTTP_429_TOO_MANY_REQUESTS,
            detail="Denní perzistentní tokenová nebo RPM kvóta uživatele byla vyčerpána.",
            headers={
                "X-RateLimit-Limit": str(effective_limit_hdr),
                "X-RateLimit-Remaining": "0",
                "X-Omnis-Retry-Scope": "DAILY_QUOTA",
                "Retry-After": str(retry_after),
            },
        )

    if dialect_name == "postgresql":
        upd_row = (
            await db.execute(
                _sa_text(
                    """
                    INSERT INTO public.user_quota_usage_daily
                        (user_id, usage_date_utc, requests_count, prompt_tokens_used, completion_tokens_used, total_tokens_used, blocked_429_count, updated_at)
                    VALUES
                        (:user_id, :usage_date, 1, :p_tok, :c_tok, :t_tok, 0, now())
                    ON CONFLICT (user_id, usage_date_utc) DO UPDATE SET
                        requests_count = user_quota_usage_daily.requests_count + 1,
                        prompt_tokens_used = user_quota_usage_daily.prompt_tokens_used + EXCLUDED.prompt_tokens_used,
                        completion_tokens_used = user_quota_usage_daily.completion_tokens_used + EXCLUDED.completion_tokens_used,
                        total_tokens_used = user_quota_usage_daily.total_tokens_used + EXCLUDED.total_tokens_used,
                        updated_at = now()
                    RETURNING requests_count, total_tokens_used
                    """
                ),
                {
                    "user_id": str(user_id),
                    "usage_date": today_utc,
                    "p_tok": prompt_add,
                    "c_tok": completion_add,
                    "t_tok": total_add,
                },
            )
        ).fetchone()
        new_requests = int(upd_row[0]) if upd_row else 1
        new_total = int(upd_row[1]) if upd_row else total_add
    else:
        usage.requests_count = int(usage.requests_count or 0) + 1
        usage.prompt_tokens_used = int(usage.prompt_tokens_used or 0) + prompt_add
        usage.completion_tokens_used = int(usage.completion_tokens_used or 0) + completion_add
        usage.total_tokens_used = int(usage.total_tokens_used or 0) + total_add
        usage.updated_at = now_utc
        new_requests = usage.requests_count
        new_total = usage.total_tokens_used

    await db.commit()
    remaining = max(0, daily_budget - new_total)
    return {
        "user_id": str(user_id),
        "usage_date_utc": today_utc.isoformat(),
        "requests_count": new_requests,
        "total_tokens_used": new_total,
        "rpm_limit": rpm_limit,
        "daily_token_budget": daily_budget,
        "remaining_tokens": remaining,
        "headers": {
            "X-RateLimit-Limit": str(daily_budget),
            "X-RateLimit-Remaining": str(remaining),
            "Retry-After": str(retry_after),
        },
    }

