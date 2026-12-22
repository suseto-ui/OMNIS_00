"""
O.M.N.I.S. Centrální Konfigurace (Pydantic v2 BaseSettings + Fail-Fast Production Guard)
"""

from __future__ import annotations

import os
from functools import lru_cache
from typing import List

from pydantic import Field

try:
    from pydantic_settings import BaseSettings, SettingsConfigDict
except ImportError:  # pragma: no cover - fallback pro čistou stdlib/Starlette bez pydantic-settings
    from pydantic import BaseModel as BaseSettings

    def SettingsConfigDict(**kwargs):
        return kwargs


DEFAULT_PRODUCTION_ORIGIN = "https://omnisbysuseto.duckdns.org"
DEFAULT_DEV_ORIGINS = (
    "https://omnisbysuseto.duckdns.org,"
    "http://localhost:3000,"
    "http://localhost:5173,"
    "http://localhost:8000"
)

_PLACEHOLDER_PREFIXES = (
    "your-secure-",
    "replace-with-",
    "changeme",
    "dummy",
    "super-secret-",
    "omnis-sync-gateway-shared-secret",
    "securepostgresmasterpassword",
    "secureapprwpassword",
    "secureauditpassword",
    "securesyncreplpassword",
)


def is_production_env(env_value: str | None = None) -> bool:
    raw = env_value if env_value is not None else os.getenv("ENV", "development")
    return raw.strip().lower() == "production"


def _is_missing_or_placeholder(value: str, min_length: int = 0) -> bool:
    cleaned = (value or "").strip()
    if not cleaned:
        return True
    if min_length > 0 and len(cleaned) < min_length:
        return True
    lowered = cleaned.lower()
    return any(lowered.startswith(prefix) for prefix in _PLACEHOLDER_PREFIXES)


def _default_allowed_origins() -> str:
    env_val = os.getenv("ALLOWED_ORIGINS")
    if env_val is not None:
        return env_val
    return DEFAULT_PRODUCTION_ORIGIN if is_production_env() else DEFAULT_DEV_ORIGINS


class OmnisSettings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", env_file_encoding="utf-8", extra="ignore")

    ENV: str = Field(default_factory=lambda: os.getenv("ENV", "development"))
    PORT: int = Field(default_factory=lambda: int(os.getenv("PORT", "8000")))
    SECRET_KEY: str = Field(default_factory=lambda: os.getenv("SECRET_KEY", ""))
    DATABASE_URL: str = Field(
        default_factory=lambda: os.getenv("DATABASE_URL", os.getenv("OMNIS_DATABASE_URL", ""))
    )
    DB_SSL_CA: str = Field(default_factory=lambda: os.getenv("DB_SSL_CA", ""))
    DB_SSL_ALLOW_SELF_SIGNED: bool = Field(
        default_factory=lambda: os.getenv("DB_SSL_ALLOW_SELF_SIGNED", "false").lower() in ("1", "true", "yes")
    )
    GEMINI_API_KEYS: str = Field(
        default_factory=lambda: os.getenv("GEMINI_API_KEYS", os.getenv("GEMINI_API_KEY", ""))
    )
    GEMINI_MODEL: str = Field(default_factory=lambda: os.getenv("GEMINI_MODEL", "gemini-3.5-flash"))
    GEMINI_EMBEDDING_MODEL: str = Field(
        default_factory=lambda: os.getenv("GEMINI_EMBEDDING_MODEL", "gemini-embedding-001")
    )
    AUDIT_HMAC_KEY: str = Field(default_factory=lambda: os.getenv("AUDIT_HMAC_KEY", ""))
    REQUIRE_APP_CHECK: bool = Field(
        default_factory=lambda: os.getenv("REQUIRE_APP_CHECK", "false").lower() in ("1", "true", "yes")
    )
    OMNIS_SYNC_API_KEY: str = Field(default_factory=lambda: os.getenv("OMNIS_SYNC_API_KEY", ""))
    OMNIS_ADMIN_SECRET_HASHES: str = Field(default_factory=lambda: os.getenv("OMNIS_ADMIN_SECRET_HASHES", ""))
    OMNIS_USER_SECRET_HASHES: str = Field(default_factory=lambda: os.getenv("OMNIS_USER_SECRET_HASHES", ""))
    OMNIS_AUDITOR_SECRET_HASHES: str = Field(default_factory=lambda: os.getenv("OMNIS_AUDITOR_SECRET_HASHES", ""))
    OMNIS_XOR_KEY: str = Field(default_factory=lambda: os.getenv("OMNIS_XOR_KEY", ""))
    GOOGLE_CLIENT_ID: str = Field(default_factory=lambda: os.getenv("GOOGLE_CLIENT_ID", ""))
    USE_OSS_POSTGRES_SYNC: bool = Field(
        default_factory=lambda: os.getenv("USE_OSS_POSTGRES_SYNC", "true").lower() in ("1", "true", "yes")
    )
    AUDIT_DATABASE_URL: str = Field(default_factory=lambda: os.getenv("AUDIT_DATABASE_URL", ""))
    ELECTRIC_URL: str = Field(default_factory=lambda: os.getenv("ELECTRIC_URL", "http://electric:3000"))
    ELECTRIC_INSECURE: bool = Field(
        default_factory=lambda: os.getenv("ELECTRIC_INSECURE", "false").lower() in ("1", "true", "yes")
    )
    ELECTRIC_MANUAL_TABLE_PUBLISHING: bool = Field(
        default_factory=lambda: os.getenv("ELECTRIC_MANUAL_TABLE_PUBLISHING", "false").lower() in ("1", "true", "yes")
    )
    AGE_GRAPH_NAME: str = Field(default_factory=lambda: os.getenv("AGE_GRAPH_NAME", "omnis_causal_graph"))
    LLM_PROVIDER_MODE: str = Field(default_factory=lambda: os.getenv("LLM_PROVIDER_MODE", "all"))
    OLLAMA_BASE_URL: str = Field(default_factory=lambda: os.getenv("OLLAMA_BASE_URL", ""))
    GEMMA_LOCAL_MODEL: str = Field(default_factory=lambda: os.getenv("GEMMA_LOCAL_MODEL", "gemma4:e4b"))
    OLLAMA_NUM_CTX: int = Field(default_factory=lambda: int(os.getenv("OLLAMA_NUM_CTX", "8192")))
    VAULT_MASTER_KEY: str = Field(default_factory=lambda: os.getenv("VAULT_MASTER_KEY", ""))

    # [FIX-03] Explicit CORS Allowlist (no wildcard *.duckdns.org / *.run.app regex)
    ALLOWED_ORIGINS: str = Field(default_factory=_default_allowed_origins)
    ALLOWED_ORIGIN_REGEX: str = Field(default_factory=lambda: os.getenv("ALLOWED_ORIGIN_REGEX", ""))

    # [FIX-09] One-time Admin Bootstrap (replaces hardcoded admin email)
    BOOTSTRAP_ADMIN_EMAIL: str = Field(default_factory=lambda: os.getenv("BOOTSTRAP_ADMIN_EMAIL", ""))
    ADMIN_BOOTSTRAP_TOKEN: str = Field(default_factory=lambda: os.getenv("ADMIN_BOOTSTRAP_TOKEN", ""))

    # [FIX-04] Inference, OCR & Document Guardrails
    MAX_UPLOAD_DECODED_BYTES: int = Field(
        default_factory=lambda: int(os.getenv("MAX_UPLOAD_DECODED_BYTES", str(10 * 1024 * 1024)))
    )
    INFERENCE_TIMEOUT_SECONDS: float = Field(
        default_factory=lambda: float(os.getenv("INFERENCE_TIMEOUT_SECONDS", "30.0"))
    )
    RATE_LIMIT_REQUESTS_PER_MINUTE: int = Field(
        default_factory=lambda: int(os.getenv("RATE_LIMIT_REQUESTS_PER_MINUTE", "30"))
    )
    RATE_LIMIT_IP_REQUESTS_PER_MINUTE: int = Field(
        default_factory=lambda: int(os.getenv("RATE_LIMIT_IP_REQUESTS_PER_MINUTE", "60"))
    )
    RATE_LIMIT_DAILY_TOKENS: int = Field(
        default_factory=lambda: int(os.getenv("RATE_LIMIT_DAILY_TOKENS", "250000"))
    )
    RATE_LIMIT_DAILY_REQUESTS: int = Field(
        default_factory=lambda: int(os.getenv("RATE_LIMIT_DAILY_REQUESTS", "120"))
    )
    RATE_LIMIT_DAILY_COST_USD: float = Field(
        default_factory=lambda: float(os.getenv("RATE_LIMIT_DAILY_COST_USD", "5.0"))
    )

    # [FIX-10] Deterministic Alembic Migrations
    ALEMBIC_RUN_MIGRATIONS: bool = Field(
        default_factory=lambda: os.getenv("ALEMBIC_RUN_MIGRATIONS", "true").lower() in ("1", "true", "yes")
    )

    @property
    def is_production(self) -> bool:
        return self.ENV.strip().lower() == "production"

    def allowed_origins_list(self) -> List[str]:
        origins = [
            origin.strip().rstrip("/")
            for origin in self.ALLOWED_ORIGINS.split(",")
            if origin.strip()
        ]
        if self.is_production:
            origins = [o for o in origins if o != "*"]
            if not origins:
                return [DEFAULT_PRODUCTION_ORIGIN]
        return origins

    def allowed_origin_regex_or_none(self) -> str | None:
        cleaned = (self.ALLOWED_ORIGIN_REGEX or "").strip()
        return cleaned if cleaned else None

    def gemini_key_list(self) -> List[str]:
        candidates = [k.strip() for k in self.GEMINI_API_KEYS.split(",") if k.strip()]
        for env_key in ("GEMINI_API_KEY", "GEMINI_API_KEY_2", "GEMINI_API_KEY_3"):
            val = os.getenv(env_key, "").strip()
            if val and val not in candidates and not _is_missing_or_placeholder(val):
                candidates.append(val)
        return candidates

    def validate_production_secrets(self) -> None:
        if not self.is_production:
            return
        missing: List[str] = []
        if _is_missing_or_placeholder(self.SECRET_KEY, min_length=24):
            missing.append("SECRET_KEY")
        if _is_missing_or_placeholder(self.AUDIT_HMAC_KEY, min_length=24):
            missing.append("AUDIT_HMAC_KEY")
        if _is_missing_or_placeholder(self.OMNIS_SYNC_API_KEY, min_length=24):
            missing.append("OMNIS_SYNC_API_KEY")
        if _is_missing_or_placeholder(self.VAULT_MASTER_KEY, min_length=24):
            missing.append("VAULT_MASTER_KEY")
        if _is_missing_or_placeholder(self.DATABASE_URL):
            missing.append("DATABASE_URL")
        if missing:
            raise RuntimeError(
                f"CRITICAL STARTUP FAILURE: Missing required production secrets: {', '.join(missing)}"
            )


@lru_cache(maxsize=1)
def get_settings() -> OmnisSettings:
    settings = OmnisSettings()
    settings.validate_production_secrets()
    return settings
