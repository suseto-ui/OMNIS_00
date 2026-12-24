"""
O.M.N.I.S. Kanonické SSOT datové kontrakty (v4.6.0-GA)
Poskytuje jednotné enumy, topologické/entropické invarianty, telemetrii kaskády LLM
a snapshot Server Vaultu pro FastAPI i bez-Pydantic testovací prostředí.
"""

from __future__ import annotations

import math
from enum import Enum
from typing import Any, Dict, List, Optional

try:
    from enum import StrEnum  # type: ignore[attr-defined]
except ImportError:  # pragma: no cover - Python < 3.11 fallback
    class StrEnum(str, Enum):  # type: ignore[no-redef]
        def __str__(self) -> str:
            return str(self.value)

try:
    from pydantic import BaseModel, ConfigDict, Field, model_validator

    HAS_PYDANTIC = True
except ImportError:  # pragma: no cover - minimální stdlib unittest běh
    HAS_PYDANTIC = False
    BaseModel = object  # type: ignore[misc,assignment]


class CircuitBreakerState(StrEnum):
    CLOSED = "CLOSED"
    HALF_OPEN = "HALF_OPEN"
    OPEN = "OPEN"


class VaultProvider(StrEnum):
    GEMINI = "GEMINI"
    GROQ = "GROQ"
    OPENROUTER = "OPENROUTER"
    SYNC = "SYNC"


class VaultSelectionMode(StrEnum):
    AUTO_ROTATION = "AUTO_ROTATION"
    MANUAL_OVERRIDE = "MANUAL_OVERRIDE"


class BillingTier(StrEnum):
    FREE_TIER = "FREE_TIER"
    PAID_TIER = "PAID_TIER"


class DomainContext(StrEnum):
    TECHNICAL_OPS = "TECHNICAL_OPS"
    CONSUMER_LEGAL = "CONSUMER_LEGAL"
    REGULATORY_COMPLIANCE = "REGULATORY_COMPLIANCE"
    GENERAL_ANALYSIS = "GENERAL_ANALYSIS"


class EntropyStatus(StrEnum):
    NOMINAL = "NOMINAL"
    WARNING = "WARNING"
    BLOCKED = "BLOCKED"


class RetryScope(StrEnum):
    BURST = "BURST"
    DAILY_QUOTA = "DAILY_QUOTA"


SHANNON_ENTROPY_WARNING_THRESHOLD = 1.90
SHANNON_ENTROPY_BIFURCATION_LIMIT = 2.08
STRESS_TENSOR_SIGMA_HARD_LIMIT = 0.85
RETRY_AFTER_BURST_MIN_SECONDS = 5
RETRY_AFTER_BURST_MAX_SECONDS = 300
RETRY_AFTER_DAILY_MIN_SECONDS = 5
RETRY_AFTER_DAILY_MAX_SECONDS = 86400
DEFAULT_429_RETRY_AFTER_SECONDS = 15

SLOT_ALIAS_MAP: Dict[str, str] = {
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
    "GROQ_API_KEY": "GROQ_PRIMARY",
    "GROQ_PRIMARY": "GROQ_PRIMARY",
    "OPENROUTER_API_KEY": "OPENROUTER_PRIMARY",
    "OPENROUTER_PRIMARY": "OPENROUTER_PRIMARY",
    "OMNIS_SYNC_API_KEY": "OMNIS_SYNC_PRIMARY",
    "OMNIS_GATEWAY_TOKEN": "OMNIS_SYNC_PRIMARY",
    "OMNIS_SYNC_PRIMARY": "OMNIS_SYNC_PRIMARY",
}

ROTATION_NOTICE_SLOTS: tuple[str, ...] = (
    "OPENROUTER_PRIMARY",
    "OMNIS_SYNC_PRIMARY",
    "GEMINI_PRIMARY",
    "GEMINI_BACKUP_3",
)


def normalize_slot_alias(slot_name: Optional[str]) -> str:
    cleaned = str(slot_name or "").strip().upper().replace(" ", "_")
    return SLOT_ALIAS_MAP.get(cleaned, cleaned)


def mask_tail_only(raw_or_preview: Optional[str]) -> str:
    """Bezpečný otisk tajemství pouze s posledními 4 znaky (žádné prefixy typu sk-or- nebo AIzaSy)."""
    cleaned = str(raw_or_preview or "").strip()
    if not cleaned or cleaned == "[NENÍ NASTAVEN]":
        return "[NENÍ NASTAVEN]"
    if len(cleaned) < 4:
        return "***"
    return f"••••{cleaned[-4:]}"


def normalize_vault_provider(raw_provider: Optional[str]) -> VaultProvider:
    val = str(raw_provider or "GEMINI").strip().upper()
    alias = {
        "GEMINI": VaultProvider.GEMINI,
        "GOOGLE": VaultProvider.GEMINI,
        "GROQ": VaultProvider.GROQ,
        "OPENROUTER": VaultProvider.OPENROUTER,
        "SYNC": VaultProvider.SYNC,
    }
    return alias.get(val, VaultProvider.GEMINI)


def compute_entropy_status(
    shannon_entropy: float,
    entropy_limit: float = SHANNON_ENTROPY_BIFURCATION_LIMIT,
) -> EntropyStatus:
    if not math.isfinite(shannon_entropy) or shannon_entropy >= entropy_limit:
        return EntropyStatus.BLOCKED
    if shannon_entropy >= SHANNON_ENTROPY_WARNING_THRESHOLD:
        return EntropyStatus.WARNING
    return EntropyStatus.NOMINAL


def compute_euler_characteristic(betti_0: int, betti_1: int, betti_2: int = 0) -> int:
    """Kanonická Eulerova charakteristika χ = β₀ − β₁ + β₂."""
    return int(betti_0) - int(betti_1) + int(betti_2)


if HAS_PYDANTIC:
    class TierAttemptTelemetry(BaseModel):
        model_config = ConfigDict(extra="forbid")

        tier_index: int = Field(ge=1)
        provider: VaultProvider
        model_id: str
        slot_alias: str
        http_status: Optional[int] = None
        latency_ms: int = Field(ge=0)
        error_code: Optional[str] = None
        error_detail: Optional[str] = None
        retry_scope: Optional[RetryScope] = None

    class TopologyMetrics(BaseModel):
        model_config = ConfigDict(extra="forbid")

        betti_0: int = Field(ge=0)
        betti_1: int = Field(ge=0)
        betti_2: int = Field(default=0, ge=0)
        euler_chi: int
        shannon_entropy: float = Field(ge=0.0)
        entropy_limit: float = Field(default=SHANNON_ENTROPY_BIFURCATION_LIMIT, gt=0.0)
        stress_tensor_sigma: float = Field(ge=0.0)
        coherence_score: float = Field(ge=0.0, le=1.0)

        @property
        def entropy_margin(self) -> float:
            return round(self.entropy_limit - self.shannon_entropy, 6)

        @property
        def entropy_status(self) -> EntropyStatus:
            return compute_entropy_status(self.shannon_entropy, self.entropy_limit)

        @property
        def g5_invariant_ok(self) -> bool:
            return math.isfinite(self.stress_tensor_sigma) and 0.0 <= self.stress_tensor_sigma < STRESS_TENSOR_SIGMA_HARD_LIMIT

        @model_validator(mode="after")
        def validate_euler_characteristic(self) -> "TopologyMetrics":
            expected = compute_euler_characteristic(self.betti_0, self.betti_1, self.betti_2)
            if self.euler_chi != expected:
                raise ValueError(
                    f"Eulerova charakteristika χ={self.euler_chi} neodpovídá β₀−β₁+β₂={expected}."
                )
            if not math.isfinite(self.shannon_entropy) or not math.isfinite(self.stress_tensor_sigma) or not math.isfinite(self.coherence_score):
                raise ValueError("Topologické metriky musí být konečná čísla (bez NaN/Inf).")
            return self

    class LocalQuotaStatus(BaseModel):
        model_config = ConfigDict(extra="forbid")

        requests_used: int = Field(ge=0)
        requests_limit: int = Field(ge=1)
        tokens_used: int = Field(ge=0)
        tokens_limit: int = Field(ge=1)
        persistence_mode: str = "IN_MEMORY_SINGLE_WORKER"
        resets_on_restart: bool = True

    class BillingCostSnapshot(BaseModel):
        model_config = ConfigDict(extra="forbid")

        billing_tier: BillingTier = BillingTier.FREE_TIER
        active_model_id: str = "gemini-3.5-flash-lite"
        estimated_token_value_usd: float = Field(default=0.0, ge=0.0)
        estimated_token_value_czk: float = Field(default=0.0, ge=0.0)
        actual_billed_usd: float = Field(default=0.0, ge=0.0)
        actual_billed_czk: float = Field(default=0.0, ge=0.0)
        eco_baseline_model: str = "gemini-3.8-flash"
        eco_baseline_usd: float = Field(default=0.0, ge=0.0)
        eco_savings_usd: float = Field(default=0.0, ge=0.0)
        eco_savings_czk: float = Field(default=0.0, ge=0.0)
        fx_usd_czk_rate: float = Field(default=23.50, gt=0.0)
        fx_source: str = "CNB_REFERENCE"
        fx_updated_at: str = ""

    class CascadeFailureTelemetry(BaseModel):
        model_config = ConfigDict(extra="forbid")

        infra_ready: bool
        infra_status_label: str
        cascade_state: CircuitBreakerState
        local_quota: LocalQuotaStatus
        tier_attempts: List[TierAttemptTelemetry] = Field(default_factory=list)
        provider_error_summary: str = ""
        retry_after_seconds: Optional[float] = Field(default=None, ge=0.0)

    class VaultSnapshot(BaseModel):
        model_config = ConfigDict(extra="forbid")

        active_admin_model_id: str
        selection_mode: VaultSelectionMode
        total_key_count: int = Field(ge=0)
        active_key_count: int = Field(ge=0)
        paused_key_count: int = Field(ge=0)
        rotation_notice_required: bool = False
        rotation_notice_slots: List[str] = Field(default_factory=list)
        billing: BillingCostSnapshot = Field(default_factory=BillingCostSnapshot)

        @model_validator(mode="after")
        def validate_key_counts(self) -> "VaultSnapshot":
            if self.active_key_count + self.paused_key_count != self.total_key_count:
                raise ValueError(
                    f"Nekonzistentní počty klíčů VaultSnapshot: active({self.active_key_count}) + "
                    f"paused({self.paused_key_count}) != total({self.total_key_count})."
                )
            return self

else:  # pragma: no cover - čistě stdlib ekvivalent pro minimální runtime
    from dataclasses import dataclass, field

    class _StdlibModel:
        def model_dump(self) -> Dict[str, Any]:
            result: Dict[str, Any] = {}
            for k, v in self.__dict__.items():
                if isinstance(v, Enum):
                    result[k] = v.value
                elif isinstance(v, list):
                    result[k] = [i.model_dump() if hasattr(i, "model_dump") else i for i in v]
                elif hasattr(v, "model_dump"):
                    result[k] = v.model_dump()
                else:
                    result[k] = v
            return result

    @dataclass
    class TierAttemptTelemetry(_StdlibModel):  # type: ignore[no-redef]
        tier_index: int
        provider: VaultProvider
        model_id: str
        slot_alias: str
        latency_ms: int = 0
        http_status: Optional[int] = None
        error_code: Optional[str] = None
        error_detail: Optional[str] = None
        retry_scope: Optional[RetryScope] = None

        def __post_init__(self) -> None:
            if self.tier_index < 1 or self.latency_ms < 0:
                raise ValueError("tier_index >= 1 a latency_ms >= 0 jsou povinné.")

    @dataclass
    class TopologyMetrics(_StdlibModel):  # type: ignore[no-redef]
        betti_0: int
        betti_1: int
        euler_chi: int
        shannon_entropy: float
        stress_tensor_sigma: float
        coherence_score: float
        betti_2: int = 0
        entropy_limit: float = SHANNON_ENTROPY_BIFURCATION_LIMIT

        def __post_init__(self) -> None:
            if self.betti_0 < 0 or self.betti_1 < 0 or self.betti_2 < 0:
                raise ValueError("Bettova čísla musí být nezáporná.")
            expected = compute_euler_characteristic(self.betti_0, self.betti_1, self.betti_2)
            if self.euler_chi != expected:
                raise ValueError(
                    f"Eulerova charakteristika χ={self.euler_chi} neodpovídá β₀−β₁+β₂={expected}."
                )
            if not (0.0 <= self.coherence_score <= 1.0):
                raise ValueError("coherence_score musí ležet v [0.0, 1.0].")
            if self.stress_tensor_sigma < 0.0 or not math.isfinite(self.stress_tensor_sigma):
                raise ValueError("stress_tensor_sigma musí být nezáporné konečné číslo.")

        @property
        def entropy_margin(self) -> float:
            return round(self.entropy_limit - self.shannon_entropy, 6)

        @property
        def entropy_status(self) -> EntropyStatus:
            return compute_entropy_status(self.shannon_entropy, self.entropy_limit)

        @property
        def g5_invariant_ok(self) -> bool:
            return math.isfinite(self.stress_tensor_sigma) and 0.0 <= self.stress_tensor_sigma < STRESS_TENSOR_SIGMA_HARD_LIMIT

    @dataclass
    class LocalQuotaStatus(_StdlibModel):  # type: ignore[no-redef]
        requests_used: int
        requests_limit: int
        tokens_used: int
        tokens_limit: int
        persistence_mode: str = "IN_MEMORY_SINGLE_WORKER"
        resets_on_restart: bool = True

    @dataclass
    class BillingCostSnapshot(_StdlibModel):  # type: ignore[no-redef]
        billing_tier: BillingTier = BillingTier.FREE_TIER
        active_model_id: str = "gemini-3.5-flash-lite"
        estimated_token_value_usd: float = 0.0
        estimated_token_value_czk: float = 0.0
        actual_billed_usd: float = 0.0
        actual_billed_czk: float = 0.0
        eco_baseline_model: str = "gemini-3.8-flash"
        eco_baseline_usd: float = 0.0
        eco_savings_usd: float = 0.0
        eco_savings_czk: float = 0.0
        fx_usd_czk_rate: float = 23.50
        fx_source: str = "CNB_REFERENCE"
        fx_updated_at: str = ""

    @dataclass
    class CascadeFailureTelemetry(_StdlibModel):  # type: ignore[no-redef]
        infra_ready: bool
        infra_status_label: str
        cascade_state: CircuitBreakerState
        local_quota: LocalQuotaStatus
        tier_attempts: List[TierAttemptTelemetry] = field(default_factory=list)
        provider_error_summary: str = ""
        retry_after_seconds: Optional[float] = None

    @dataclass
    class VaultSnapshot(_StdlibModel):  # type: ignore[no-redef]
        active_admin_model_id: str
        selection_mode: VaultSelectionMode
        total_key_count: int
        active_key_count: int
        paused_key_count: int
        rotation_notice_required: bool = False
        rotation_notice_slots: List[str] = field(default_factory=list)
        billing: BillingCostSnapshot = field(default_factory=BillingCostSnapshot)

        def __post_init__(self) -> None:
            if (
                self.total_key_count < 0
                or self.active_key_count < 0
                or self.paused_key_count < 0
                or (self.active_key_count + self.paused_key_count != self.total_key_count)
            ):
                raise ValueError(
                    f"Nekonzistentní počty klíčů VaultSnapshot: active({self.active_key_count}) + "
                    f"paused({self.paused_key_count}) != total({self.total_key_count})."
                )
