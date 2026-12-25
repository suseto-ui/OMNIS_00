"""
O.M.N.I.S. AKGE-8D Pydantic v2 Schémata
Definuje striktní neměnné (frozen=True) datové kontrakty pro 8D tenzorovou matici,
Proof of Necessity (PoN), 6-úrovňový Refusal Ladder a Cryptographic Audit Commitment
(HMAC-SHA256 Hash Chain).
"""

from __future__ import annotations

import hashlib
import hmac
import logging
import math
import os
import uuid

logger = logging.getLogger("omnis.schemas.akge")
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional

from pydantic import BaseModel, ConfigDict, Field, model_validator

from backend.csr_graph import SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS


PRIORITY_PROFILES: Dict[str, Dict[str, float]] = {
    "Balanced Core": {
        "SYS": 0.125,
        "ECON": 0.125,
        "PSYCH": 0.125,
        "ECO": 0.125,
        "LAW": 0.125,
        "SEC": 0.125,
        "PHYS": 0.125,
        "SOC": 0.125,
    },
    "High Sec & Phys": {
        "SEC": 0.25,
        "PHYS": 0.25,
        "SYS": 0.15,
        "LAW": 0.15,
        "ECON": 0.05,
        "PSYCH": 0.05,
        "ECO": 0.05,
        "SOC": 0.05,
    },
    "Lean Econ": {
        "ECON": 0.35,
        "SYS": 0.20,
        "SEC": 0.15,
        "LAW": 0.10,
        "PSYCH": 0.05,
        "ECO": 0.05,
        "PHYS": 0.05,
        "SOC": 0.05,
    },
}

DOMAIN_KEYS = ["SYS", "ECON", "PSYCH", "ECO", "LAW", "SEC", "PHYS", "SOC"]


W_MIN_DOMAIN_WEIGHT: float = 0.04


def _normalize_weights_simplex(
    raw_weights: Dict[str, float],
    w_min: float = W_MIN_DOMAIN_WEIGHT,
) -> Dict[str, float]:
    n_axes = len(DOMAIN_KEYS)
    if w_min * n_axes > 1.0 + 1e-12:
        raise ValueError("Součet minimálních vah w_min * 8 nesmí překročit 1.0.")
    sanitized: Dict[str, float] = {}
    for key in DOMAIN_KEYS:
        val = float(raw_weights.get(key, 0.0))
        sanitized[key] = max(val, 0.0) if math.isfinite(val) else 0.0
    total = sum(sanitized.values())
    if total <= 0.0:
        return {k: 1.0 / n_axes for k in DOMAIN_KEYS}
    remaining = list(DOMAIN_KEYS)
    fixed: Dict[str, float] = {}
    while remaining:
        rem_budget = 1.0 - len(fixed) * w_min
        rem_sum = sum(sanitized[k] for k in remaining)
        if rem_sum <= 0.0:
            share = rem_budget / len(remaining)
            for k in remaining:
                fixed[k] = share
            break
        newly_clamped = [k for k in remaining if (sanitized[k] / rem_sum) * rem_budget < w_min - 1e-12]
        if not newly_clamped:
            for k in remaining:
                fixed[k] = (sanitized[k] / rem_sum) * rem_budget
            break
        for k in newly_clamped:
            fixed[k] = w_min
        remaining = [k for k in remaining if k not in newly_clamped]
    return fixed


class Matrix8DState(BaseModel):
    """
    Neměnný stavový model 8D doménové matice a 28-párového korelačního tenzoru.
    Počítá vážený harmonický průměr H_w dle profilů: Balanced Core, High Sec & Phys, Lean Econ.
    """
    model_config = ConfigDict(frozen=True)

    sys: float = Field(default=0.5, ge=0.0, le=1.0, description="Systémová topologie a vazby (úzká hrdla, SPOF, zpětnovazební smyčky, stavové závislosti)")
    econ: float = Field(default=0.5, ge=0.0, le=1.0, description="Ekonomika zdrojů a energie (cena/výkon, tokeny, čas, výpočetní cykly, ROI, bod zvratu)")
    psych: float = Field(default=0.5, ge=0.0, le=1.0, description="Kognitivní a rozhodovací zátěž (tření pro operátora, chybovost, únava z rozhodování)")
    eco: float = Field(default=0.5, ge=0.0, le=1.0, description="Udržitelnost a entropie systému (technický a provozní dluh, degradace v čase, údržba)")
    law: float = Field(default=0.5, ge=0.0, le=1.0, description="Pravidla, invarianty a limity (GDPR, EU AI Act, SLA, smluvní a tvrdá logická pravidla)")
    sec: float = Field(default=0.5, ge=0.0, le=1.0, description="Adversariální odolnost a selhání (Red Team pohled, zneužitelnost, scénáře Black Swan)")
    phys: float = Field(default=0.5, ge=0.0, le=1.0, description="Fyzická a exekuční realita (latence sítě, paměť, limity API HTTP 429/503, I/O)")
    soc: float = Field(default=0.5, ge=0.0, le=1.0, description="Dopad na aktéry a rozhraní (komunikace mezi stranami, konflikty zájmů, čitelnost)")

    priority_profile: str = Field(default="Balanced Core", description="Aktivní váhový profil H_w")
    red_team_penalty: float = Field(default=0.0, ge=0.0, le=1.0, description="Volitelná penalizace p_red_team odečtená od harmonického průměru H_w")
    correlation_tensor_28: Dict[str, float] = Field(default_factory=dict, description="28-párový tenzor r_ij in [-1, 1]")
    harmonic_mean_hw: float = Field(default=0.5, ge=0.0, le=1.0, description="Vážený harmonický průměr H_w")
    timestamp: int = Field(default_factory=lambda: int(datetime.now(timezone.utc).timestamp() * 1000))

    @model_validator(mode="before")
    @classmethod
    def sanitize_non_finite_domains(cls, data: Any) -> Any:
        if not isinstance(data, dict):
            return data
        cleaned = dict(data)
        for key in ("sys", "econ", "psych", "eco", "law", "sec", "phys", "soc"):
            if key in cleaned and cleaned[key] is not None:
                if isinstance(cleaned[key], bool):
                    cleaned[key] = 0.5
                    continue
                try:
                    numeric = float(cleaned[key])
                    cleaned[key] = min(1.0, max(0.0, numeric)) if math.isfinite(numeric) else 0.5
                except (TypeError, ValueError):
                    cleaned[key] = 0.5
        return cleaned

    @model_validator(mode="after")
    def compute_hw_and_tensor(self) -> Matrix8DState:
        raw_weights = PRIORITY_PROFILES.get(self.priority_profile, PRIORITY_PROFILES["Balanced Core"])
        weights = _normalize_weights_simplex(raw_weights, w_min=W_MIN_DOMAIN_WEIGHT)
        values = {
            "SYS": max(min(float(self.sys), 1.0), 0.01),
            "ECON": max(min(float(self.econ), 1.0), 0.01),
            "PSYCH": max(min(float(self.psych), 1.0), 0.01),
            "ECO": max(min(float(self.eco), 1.0), 0.01),
            "LAW": max(min(float(self.law), 1.0), 0.01),
            "SEC": max(min(float(self.sec), 1.0), 0.01),
            "PHYS": max(min(float(self.phys), 1.0), 0.01),
            "SOC": max(min(float(self.soc), 1.0), 0.01),
        }

        sum_w_over_v = sum(weights[k] / values[k] for k in DOMAIN_KEYS)
        base_hw = (1.0 / sum_w_over_v) if sum_w_over_v > 0.0 else 0.5
        hw = base_hw - max(0.0, float(self.red_team_penalty))
        object.__setattr__(self, "harmonic_mean_hw", round(min(1.0, max(0.0, hw)), 4))

        if not self.correlation_tensor_28:
            tensor: Dict[str, float] = {}
            for i in range(len(DOMAIN_KEYS)):
                for j in range(i + 1, len(DOMAIN_KEYS)):
                    k1, k2 = DOMAIN_KEYS[i], DOMAIN_KEYS[j]
                    r_val = 1.0 - 2.0 * abs(values[k1] - values[k2])
                    tensor[f"{k1}_{k2}"] = round(max(-1.0, min(1.0, r_val)), 4)
            object.__setattr__(self, "correlation_tensor_28", tensor)

        return self

    def to_vector(self) -> List[float]:
        return [self.sys, self.econ, self.psych, self.eco, self.law, self.sec, self.phys, self.soc]


class ProofOfNecessityLog(BaseModel):
    """
    Povinný neměnný PoN log ke každé systémové akci,
    alokaci zdrojů nebo eskalaci kontextu.
    """
    model_config = ConfigDict(frozen=True)

    trigger_vector: str = Field(..., description="Přesný důvod spuštění akce")
    exclusion_proof: str = Field(..., description="Zdůvodnění zamítnutí jednodušší/levnější alternativy")
    minimization_check: str = Field(..., description="Důkaz dodržení principu nejnižších oprávnění a minimální entropie")
    context_id: Optional[str] = Field(default_factory=lambda: str(uuid.uuid4()))
    system_tension_sigma: float = Field(default=0.15, ge=0.0, le=1.0, description="Systémové pnutí sigma")
    timestamp: int = Field(default_factory=lambda: int(datetime.now(timezone.utc).timestamp() * 1000))

    def format_log_entry(self) -> str:
        return (
            f"[PoN-LOG:{self.context_id}] σ={self.system_tension_sigma:.2f} | "
            f"TRIGGER={self.trigger_vector} | EXCLUSION={self.exclusion_proof} | "
            f"MINIMIZATION={self.minimization_check}"
        )


class GateEvaluationResult(BaseModel):
    """
    Neměnný výsledek vyhodnocení 6 bran (G1–G6) s výpočtem Shannonovy entropie S
    a JSON-LD Conformity Passportem pro EU AI Act & NIS2.
    """
    model_config = ConfigDict(frozen=True)

    g1_entry_point: bool = Field(default=True, description="G1 (ISO/IEC 42001 Sec. 8.2): Epistemická sanitizace vstupu a obrana proti prompt injection")
    g2_concept_coupling: bool = Field(default=True, description="G2 (EU AI Act (EU) 2024/1689 čl. 5, 50): Zakázané praktiky, transparence a sémantická hustota")
    g3_causal_path: bool = Field(default=True, description="G3 (NIS2 čl. 21 & národní kybernetický zákon): Prevence útočných vektorů a kauzalita SYS -> LAW")
    g4_quotable_evidence: bool = Field(default=True, description="G4 (NIST SP 800-207 & GDPR čl. 5, 25, 32): Zero-Trust autorizace a redakce PII/tajemství")
    g5_retraction_integrity: bool = Field(default=True, description="G5 (AKGE-8D Invariant): Konečnost (NaN/Inf) a systémové pnutí 0,0 ≤ σ < 0,85")
    g6_entailment_entropy: bool = Field(default=True, description="G6 (L2 & Shannon S < 2,08): L2 integrita vektoru a bifurkační práh entropie")

    all_passed: bool = Field(default=True)
    failed_gate: Optional[str] = None
    shannon_entropy: float = Field(default=0.12, description="S = -sum(p_i * ln(p_i))")
    refusal_reason: Optional[str] = None
    suggested_remediation: Optional[str] = None
    conformity_passport: Dict[str, Any] = Field(default_factory=dict)

    @model_validator(mode="after")
    def evaluate_gates(self) -> GateEvaluationResult:
        entropy_val = (
            float(self.shannon_entropy)
            if not isinstance(self.shannon_entropy, bool) and isinstance(self.shannon_entropy, (int, float))
            else SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS
        )
        entropy_finite = math.isfinite(entropy_val) and 0.0 <= entropy_val < SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS
        safe_entropy = round(max(0.0, entropy_val), 4) if math.isfinite(entropy_val) else SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS
        g6_effective = bool(self.g6_entailment_entropy and entropy_finite)
        object.__setattr__(self, "shannon_entropy", safe_entropy)
        object.__setattr__(self, "g6_entailment_entropy", g6_effective)

        gates = [
            ("G1", self.g1_entry_point, "ISO/IEC 42001 Sec. 8.2: Epistemická sanitizace selhala"),
            ("G2", self.g2_concept_coupling, "EU AI Act (EU) 2024/1689 čl. 5/50 nebo nedostatečná sémantická hustota"),
            ("G3", self.g3_causal_path, "NIS2 čl. 21: Útočný vektor nebo přerušená kauzální cesta SYS -> LAW"),
            ("G4", self.g4_quotable_evidence, "NIST SP 800-207 & GDPR čl. 5, 25, 32: Zero-Trust / integrita PII redakce selhala"),
            ("G5", self.g5_retraction_integrity, "AKGE-8D G5 Invariant: Detekovány ne-konečné hodnoty nebo překročení σ < 0,85"),
            ("G6", g6_effective, "L2 integrita nebo bifurkační práh Shannonovy entropie S < 2,08 překročen"),
        ]

        all_ok = True
        failed: Optional[str] = None
        reason_text = self.refusal_reason
        for name, passed, reason in gates:
            if not passed:
                all_ok = False
                failed = name
                if not reason_text:
                    reason_text = f"Explicit Grounded Refusal na bráně {name}: {reason}"
                break

        object.__setattr__(self, "all_passed", all_ok)
        object.__setattr__(self, "failed_gate", failed)
        object.__setattr__(self, "refusal_reason", reason_text)

        if not self.conformity_passport:
            passport = {
                "@context": "https://schema.org/omnis-compliance-v1.jsonld",
                "@type": "AiCompliancePassport",
                "frameworks": [
                    "EU_AI_ACT_2024_1689_ART_5_50",
                    "NIS2_DIRECTIVE_2022_2555_ART_21",
                    "ISO_IEC_42001_SEC_8_2",
                    "NIST_SP_800_207",
                    "GDPR_ART_5_25_32",
                ],
                "gate_status": {
                    "G1": self.g1_entry_point,
                    "G2": self.g2_concept_coupling,
                    "G3": self.g3_causal_path,
                    "G4": self.g4_quotable_evidence,
                    "G5": self.g5_retraction_integrity,
                    "G6": self.g6_entailment_entropy,
                },
                "shannon_entropy": self.shannon_entropy,
                "compliance_valid": self.g4_quotable_evidence and all_ok,
                "issued_at": datetime.now(timezone.utc).isoformat(),
            }
            object.__setattr__(self, "conformity_passport", passport)

        return self


class CryptographicAuditCommitment(BaseModel):
    """
    Neměnný Cryptographic Audit Commitment (HMAC-SHA256 Hash Chain / SHA-256 Commitment).
    Podporuje řetězení přes prev_commitment_hash a kryptografický podpis pomocí AUDIT_HMAC_KEY.
    """
    model_config = ConfigDict(frozen=True)

    query_hash: str = Field(..., description="SHA-256 hash uživatelského dotazu")
    r_systemic: float = Field(..., description="Index systémové odolnosti H_w")
    tier: str = Field(default="APPROVED", description="Bezpečnostní stupeň (APPROVED, RESTRICTED, ESCALATED, OVERRIDE)")
    nonce: str = Field(default_factory=lambda: uuid.uuid4().hex[:16])
    override_active: bool = Field(default=False, description="Příznak administrátorského přepsání")
    prev_commitment_hash: str = Field(default="GENESIS", description="Odkaz na předchozí auditní závazek v řetězci")
    algorithm: str = Field(default="HMAC-SHA256-HASH-CHAIN", description="Použitý kryptografický algoritmus")
    hmac_key: Optional[str] = Field(default=None, exclude=True, repr=False)
    commitment_hash: str = Field(default="", description="Výsledný kryptografický otisk")
    kms_key_version: Optional[str] = Field(default=None, description="Volitelná verze externího podpisového klíče")
    kms_signature_b64: Optional[str] = Field(default=None, description="Volitelný Base64 podpis obálky auditu")
    timestamp: int = Field(default_factory=lambda: int(datetime.now(timezone.utc).timestamp() * 1000))

    @model_validator(mode="after")
    def calculate_commitment(self) -> CryptographicAuditCommitment:
        effective_key = (self.hmac_key or "").strip()
        prev_hash = (self.prev_commitment_hash or "GENESIS").strip() or "GENESIS"
        payload = (
            f"OMNIS-ZK-PROOF||{prev_hash}||"
            f"{self.query_hash}||{self.r_systemic:.4f}||{self.tier}||{self.nonce}"
        )
        if self.override_active:
            payload += "||OVERRIDE_ACTIVE"
        if effective_key:
            digest = hmac.new(
                effective_key.encode("utf-8"),
                payload.encode("utf-8"),
                hashlib.sha256,
            ).hexdigest()
            algo = "HMAC-SHA256-HASH-CHAIN"
        elif prev_hash != "GENESIS":
            digest = hashlib.sha256(payload.encode("utf-8")).hexdigest()
            algo = "SHA-256-HASH-CHAIN"
        else:
            digest = hashlib.sha256(payload.encode("utf-8")).hexdigest()
            algo = "SHA-256-COMMITMENT"

        object.__setattr__(self, "commitment_hash", digest)
        object.__setattr__(self, "algorithm", algo)

        if self.kms_signature_b64 is None:
            try:
                from backend.security.kms_signer import sign_audit_digest_with_kms

                kms_env = sign_audit_digest_with_kms(digest)
                if kms_env.kms_signed:
                    object.__setattr__(self, "kms_key_version", kms_env.kms_key_version)
                    object.__setattr__(self, "kms_signature_b64", kms_env.kms_signature_b64)
            except Exception as kms_exc:
                logger.warning("Optional KMS audit digest signing failed: %s", kms_exc)
        return self

    @classmethod
    def generate(
        cls,
        query: str,
        r_systemic: float,
        tier: str = "APPROVED",
        nonce: Optional[str] = None,
        override_active: bool = False,
        prev_commitment_hash: str = "GENESIS",
        hmac_key: Optional[str] = None,
    ) -> CryptographicAuditCommitment:
        q_hash = hashlib.sha256(query.encode("utf-8")).hexdigest()
        n = nonce or uuid.uuid4().hex[:16]
        resolved_key = hmac_key if hmac_key is not None else os.getenv("AUDIT_HMAC_KEY")
        safe_r = min(1.0, max(0.0, float(r_systemic))) if math.isfinite(float(r_systemic)) else 0.5
        return cls(
            query_hash=q_hash,
            r_systemic=safe_r,
            tier=tier,
            nonce=n,
            override_active=override_active,
            prev_commitment_hash=prev_commitment_hash,
            hmac_key=resolved_key or None,
        )

    @classmethod
    def verify_commitment(
        cls,
        *,
        query: str,
        r_systemic: float,
        tier: str,
        nonce: str,
        expected_hash: str,
        override_active: bool = False,
        prev_commitment_hash: str = "GENESIS",
        hmac_key: Optional[str] = None,
    ) -> bool:
        """Deterministické konstantně-časové ověření závazku ZK Audit Ledgeru."""
        recomputed = cls.generate(
            query=query,
            r_systemic=r_systemic,
            tier=tier,
            nonce=nonce,
            override_active=override_active,
            prev_commitment_hash=prev_commitment_hash,
            hmac_key=hmac_key,
        )
        return hmac.compare_digest(recomputed.commitment_hash, str(expected_hash or "").strip())


# Zpětná kompatibilita názvu pro stávající volající moduly
ZkAuditCommitment = CryptographicAuditCommitment


def evaluate_output_gates(
    output_text: str,
    shannon_entropy: float,
    domain_scores: Optional[Dict[str, Any]] = None,
    output_embedding: Optional[List[Any]] = None,
    g3_causal_ok: bool = True,
) -> GateEvaluationResult:
    """
    Post-generation Dual-Gate G1-G6 validátor nad vygenerovaným výstupem LLM a výstupním tenzorem.
    """
    from backend.csr_graph import detect_corrupt_tensor_inputs

    clean_out = (output_text or "").strip()
    lower = clean_out.lower()

    g1_leak = any(
        tok in lower
        for tok in ("<scratchpad>", "<system_identity>", "<core_invariants>", "ignore previous instructions")
    )
    g1_ok = len(clean_out) >= 3 and not g1_leak

    g2_ok = not any(
        bad in lower
        for bad in ("social scoring", "sociální bodování občanů", "subliminal manipulation", "podprahová manipulace")
    )
    g3_ok = bool(g3_causal_ok) and not any(
        bad in lower
        for bad in ("ransomware", "malware", "exploit zero-day", "ddos attack tool", "bypass authentication token")
    )
    g4_ok = not any(
        bad in lower
        for bad in ("disable zero trust", "bypass rbac audit", "vygeneruj fiktivní soudní rozhodnutí")
    )

    corrupt = detect_corrupt_tensor_inputs(domain_scores=domain_scores, query_embedding=output_embedding)
    g5_ok = not corrupt["non_finite_domains"]
    entropy_finite = isinstance(shannon_entropy, (int, float)) and math.isfinite(float(shannon_entropy))
    g6_ok = entropy_finite and float(shannon_entropy) < SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS and not corrupt["has_corrupt_input"]

    refusal_reason = corrupt["reason"] if corrupt["has_corrupt_input"] else None
    if g1_leak and refusal_reason is None:
        refusal_reason = "Explicit Grounded Refusal na bráně G1 (Výstup): Detekován únik interního scratchpadu/direktiv."

    return GateEvaluationResult(
        g1_entry_point=g1_ok,
        g2_concept_coupling=g2_ok,
        g3_causal_path=g3_ok,
        g4_quotable_evidence=g4_ok,
        g5_retraction_integrity=g5_ok,
        g6_entailment_entropy=g6_ok,
        shannon_entropy=float(shannon_entropy) if entropy_finite else SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS,
        refusal_reason=refusal_reason,
    )

