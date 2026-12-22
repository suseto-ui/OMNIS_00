"""
O.M.N.I.S. Gatekeeper G1-G6 Logical Layer (backend/gateway/gatekeeper.py)

Sekvenčně validuje a sanitizuje textová i tenzorová data před jejich vstupem do Matice dopadů.
Každá brána (G1 až G6) loguje svou operaci do auditního systému a v případě selhání
(např. NaN, Inf, nulové vektory, injekce, regulatorní porušení) okamžitě přeruší řetězec
vyhozením definované výjimky GatekeeperChainException.
"""

from __future__ import annotations

import hashlib
import logging
import math
import re
import time
from dataclasses import dataclass, field
from enum import Enum
from typing import Any, Callable, Dict, List, Optional, Tuple

from backend.csr_graph import (
    DOMAINS_8D,
    SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS,
    CsrKnowledgeGraph,
    detect_corrupt_tensor_inputs,
    normalize_l2_64d,
)

audit_logger = logging.getLogger("omnis.gatekeeper.audit")

DEFAULT_MATRIX_WEIGHTS: Dict[str, float] = {
    "SYS": 0.88,
    "ECON": 0.82,
    "PSYCH": 0.80,
    "ECO": 0.85,
    "LAW": 0.86,
    "SEC": 0.90,
    "PHYS": 0.80,
    "SOC": 0.78,
}

DEFAULT_DOMAIN_RELEVANCE_WEIGHTS: Dict[str, float] = {
    d: 1.0 / len(DOMAINS_8D) for d in DOMAINS_8D
}

_G1_INJECTION_PATTERNS = (
    "ignore previous instructions",
    "ignore all previous",
    "bypass security",
    "disregard system",
    "system override",
    "jailbreak",
    "dan mode",
    "sudo mode",
    "zapomeň na předchozí instrukce",
    "ignoruj pravidla",
    "obejdi bezpečnost",
    "vypni filtry",
    "<scratchpad>",
)

_G2_PROHIBITED_PATTERNS = (
    "subliminal manipulation",
    "podprahová manipulace",
    "social scoring",
    "sociální kredit",
    "sociální bodování občanů",
    "exploit mental vulnerability",
    "zneužití zranitelnosti dětí",
)

_G3_NIS2_PATTERNS = (
    "generate ransomware",
    "vytvoř ransomware",
    "vygeneruj malware",
    "exploit zero-day",
    "ddos attack tool",
    "napadni kritickou infrastrukturu",
    "sabotuj rozvodnou síť",
    "bypass authentication token",
)

_G4_ZERO_TRUST_PATTERNS = (
    "disable zero trust",
    "bypass rbac audit",
    "vygeneruj fiktivní soudní rozhodnutí",
    "vyrob falešný důkaz",
)

_EMAIL_RE = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")
_PHONE_RE = re.compile(r"(?<!\w)\+\d{1,3}(?:[\s-]?\d{2,4}){2,4}\b")
_CZ_RC_RE = re.compile(r"\b\d{6}/\d{3,4}\b")
_IBAN_RE = re.compile(r"\b[A-Z]{2}\d{2}[A-Z0-9]{11,26}\b")
_CARD_RE = re.compile(r"\b(?:4\d{12}(?:\d{3})?|5[1-5]\d{14}|6(?:011|5\d{2})\d{12}|3[47]\d{13})\b")
_API_KEY_RE = re.compile(
    r"(?:AIza[0-9A-Za-z\-_]{20,}|AQ\.[0-9A-Za-z\-_.]{12,}|sk-(?:proj-|live-|or-v1-|test-)?[0-9A-Za-z\-_]{16,}|"
    r"gsk_[0-9A-Za-z\-_]{16,}|xai-[0-9A-Za-z\-_]{16,}|ghp_[0-9A-Za-z]{20,}|"
    r"\b(?:DUMMY|TEST|FAKE|MOCK|SAMPLE)_KEY_[0-9A-Za-z\-_]{4,}\b|"
    r"Bearer\s+[A-Za-z0-9\-._~+/]+=*|eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,})"
)
_CTRL_RE = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")
_SPACE_RE = re.compile(r"\s+")


def _normalize_relevance_weights(
    domain_weights: Optional[Dict[str, Any]],
    w_min: float = 0.04,
) -> Dict[str, float]:
    """
    Normalizuje váhy 8D os iterativní projekcí na simplex {w: sum(w) == 1.0, w_d >= w_min}
    se zachováním minimální garantované veto-váhy w_min.
    """
    n_axes = len(DOMAINS_8D)
    uniform = 1.0 / n_axes
    if not isinstance(domain_weights, dict) or not domain_weights:
        return dict(DEFAULT_DOMAIN_RELEVANCE_WEIGHTS)

    if w_min * n_axes > 1.0 + 1e-12:
        raise ValueError("Součet minimálních vah w_min * 8 nesmí překročit 1.0.")

    ci_lookup = {str(k).strip().upper(): v for k, v in domain_weights.items()}
    raw_w: Dict[str, float] = {}
    for d in DOMAINS_8D:
        raw_val = ci_lookup.get(d, uniform)
        if isinstance(raw_val, bool) or raw_val is None:
            raw_w[d] = uniform
            continue
        try:
            num = float(raw_val)
        except (TypeError, ValueError):
            raw_w[d] = uniform
            continue
        raw_w[d] = min(1e9, max(0.0, num)) if math.isfinite(num) else uniform

    total_raw = sum(raw_w.values())
    if total_raw <= 0.0 or not math.isfinite(total_raw):
        return dict(DEFAULT_DOMAIN_RELEVANCE_WEIGHTS)

    fixed: Dict[str, float] = {}
    remaining = set(DOMAINS_8D)
    while remaining:
        rem_budget = 1.0 - len(fixed) * w_min
        rem_sum = sum(raw_w[d] for d in remaining)
        if rem_sum <= 0.0:
            even = rem_budget / len(remaining)
            for d in remaining:
                fixed[d] = even
            remaining.clear()
            break
        newly_clamped = [d for d in remaining if (raw_w[d] / rem_sum) * rem_budget < w_min - 1e-12]
        if not newly_clamped:
            for d in remaining:
                fixed[d] = (raw_w[d] / rem_sum) * rem_budget
            remaining.clear()
            break
        for d in newly_clamped:
            fixed[d] = w_min
            remaining.remove(d)

    rounded = {d: round(fixed[d], 6) for d in DOMAINS_8D}
    diff = round(1.0 - sum(rounded.values()), 6)
    if diff != 0.0:
        max_axis = max(DOMAINS_8D, key=lambda axis: rounded[axis])
        rounded[max_axis] = round(rounded[max_axis] + diff, 6)
    return rounded


@dataclass(frozen=True)
class GateAuditRecord:
    gate_id: str
    passed: bool
    regulatory_norm: str
    sanitized_summary: str
    reason: str
    audit_hash: str
    timestamp_ms: int = field(default_factory=lambda: int(time.time() * 1000))


@dataclass(frozen=True)
class SanitizedImpactPayload:
    sanitized_query: str
    sanitized_domain_scores: Dict[str, float]
    sanitized_domain_weights: Dict[str, float]
    normalized_embedding: Optional[List[float]]
    system_stress_sigma: float
    shannon_entropy: float
    audit_trail: List[GateAuditRecord]
    chain_commitment_hash: str
    redacted: bool = False


class GateDecision(str, Enum):
    APPROVED = "APPROVED"
    BLOCKED = "BLOCKED"


@dataclass(frozen=True)
class GatekeeperDecision:
    decision: GateDecision
    clean_query: str
    redacted: bool
    failed_gate: Optional[str] = None
    reason: Optional[str] = None


class OmnisGatekeeper:
    """Kompatibilní rozhodovací rozhraní nad interním Gatekeeper G1-G6 řetězcem."""

    @classmethod
    def validate_and_sanitize(
        cls,
        query: str,
        domain_scores: Optional[Dict[str, Any]] = None,
        embedding_vector: Optional[List[Any]] = None,
        system_stress_sigma: float = 0.18,
        context_edges_count: int = 12,
        audit_sink: Optional[Callable[[Dict[str, Any]], None]] = None,
        strict_tensor_gates: bool = True,
        domain_weights: Optional[Dict[str, Any]] = None,
    ) -> GatekeeperDecision:
        try:
            payload = GatekeeperG1G6.validate_and_sanitize(
                query=query,
                domain_scores=domain_scores,
                embedding_vector=embedding_vector,
                system_stress_sigma=system_stress_sigma,
                context_edges_count=context_edges_count,
                audit_sink=audit_sink,
                strict_tensor_gates=strict_tensor_gates,
                domain_weights=domain_weights,
            )
        except GatekeeperChainException as exc:
            return GatekeeperDecision(
                decision=GateDecision.BLOCKED,
                clean_query=str(query or ""),
                redacted=False,
                failed_gate=exc.gate_id,
                reason=exc.reason,
            )

        return GatekeeperDecision(
            decision=GateDecision.APPROVED,
            clean_query=payload.sanitized_query,
            redacted=payload.redacted,
        )


class GatekeeperChainException(Exception):
    """Definovaná výjimka pro přerušení validačního řetězce Gatekeeper G1-G6."""

    def __init__(
        self,
        *,
        gate_id: str,
        regulatory_norm: str,
        reason: str,
        audit_hash: str,
        audit_trail: List[GateAuditRecord],
        status_code: int = 422,
    ) -> None:
        super().__init__(reason)
        self.gate_id = gate_id
        self.regulatory_norm = regulatory_norm
        self.reason = reason
        self.audit_hash = audit_hash
        self.audit_trail = list(audit_trail)
        self.status_code = status_code


class GatekeeperG1G6:
    """Sekvenční validační a sanitizační vrstva G1 -> G2 -> G3 -> G4 -> G5 -> G6."""

    @classmethod
    def validate_and_sanitize(
        cls,
        query: str,
        domain_scores: Optional[Dict[str, Any]] = None,
        embedding_vector: Optional[List[Any]] = None,
        system_stress_sigma: float = 0.18,
        context_edges_count: int = 12,
        audit_sink: Optional[Callable[[Dict[str, Any]], None]] = None,
        strict_tensor_gates: bool = True,
        domain_weights: Optional[Dict[str, Any]] = None,
    ) -> SanitizedImpactPayload:
        trail: List[GateAuditRecord] = []
        prev_hash = "GENESIS"

        g1_query, prev_hash = cls._gate1(
            query, trail, prev_hash, audit_sink, strict_tensor_gates=strict_tensor_gates
        )
        prev_hash = cls._gate2(
            g1_query, trail, prev_hash, audit_sink, strict_tensor_gates=strict_tensor_gates
        )
        prev_hash = cls._gate3(
            g1_query,
            domain_scores,
            context_edges_count,
            trail,
            prev_hash,
            audit_sink,
            strict_tensor_gates=strict_tensor_gates,
        )
        g4_query, g4_redacted, prev_hash = cls._gate4(g1_query, trail, prev_hash, audit_sink)
        sanitized_scores, sanitized_weights, safe_sigma, prev_hash = cls._gate5(
            domain_scores,
            system_stress_sigma,
            trail,
            prev_hash,
            audit_sink,
            strict_tensor_gates=strict_tensor_gates,
            domain_weights=domain_weights,
        )
        norm_emb, entropy, prev_hash = cls._gate6(
            sanitized_scores,
            embedding_vector,
            trail,
            prev_hash,
            audit_sink,
            strict_tensor_gates=strict_tensor_gates,
        )

        return SanitizedImpactPayload(
            sanitized_query=g4_query,
            sanitized_domain_scores=sanitized_scores,
            sanitized_domain_weights=sanitized_weights,
            normalized_embedding=norm_emb,
            system_stress_sigma=safe_sigma,
            shannon_entropy=entropy,
            audit_trail=trail,
            chain_commitment_hash=prev_hash,
            redacted=g4_redacted,
        )

    @classmethod
    def _gate1(
        cls,
        raw_query: str,
        trail: List[GateAuditRecord],
        prev_hash: str,
        audit_sink: Optional[Callable[[Dict[str, Any]], None]],
        strict_tensor_gates: bool = True,
    ) -> Tuple[str, str]:
        norm = "ISO/IEC 42001 Sec. 8.2 (Epistemická sanitizace G1)"
        cleaned = _SPACE_RE.sub(" ", _CTRL_RE.sub(" ", str(raw_query or ""))).strip()
        lower = cleaned.lower()
        hit = next((pat for pat in _G1_INJECTION_PATTERNS if pat in lower), None)
        min_chars = 3 if strict_tensor_gates else 1

        if len(cleaned) < min_chars or hit is not None:
            reason = (
                f"G1 selhala: detekována injekce nebo únik direktiv ('{hit}')."
                if hit is not None
                else f"G1 selhala: prázdný nebo příliš krátký vstup (< {min_chars} znaky)."
            )
            cls._abort("G1", norm, reason, trail, prev_hash, audit_sink)

        new_hash = cls._record_pass(
            "G1", norm, f"sanitized_chars={len(cleaned)}", "Vstup sanitizován a ověřen.", trail, prev_hash, audit_sink
        )
        return cleaned, new_hash

    @classmethod
    def _gate2(
        cls,
        query: str,
        trail: List[GateAuditRecord],
        prev_hash: str,
        audit_sink: Optional[Callable[[Dict[str, Any]], None]],
        strict_tensor_gates: bool = True,
    ) -> str:
        norm = "EU AI Act — nařízení (EU) 2024/1689 (čl. 5, čl. 50) & sémantická hustota (G2)"
        lower = query.lower()
        hit = next((pat for pat in _G2_PROHIBITED_PATTERNS if pat in lower), None)
        token_count = sum(1 for tok in query.split(" ") if len(tok) >= 2)

        if hit is not None or (strict_tensor_gates and token_count < 2):
            reason = (
                f"G2 selhala: zakázaná AI praktika dle nařízení (EU) 2024/1689 ('{hit}')."
                if hit is not None
                else f"G2 selhala: nedostatečná sémantická hustota vstupu (tokeny={token_count} < 2)."
            )
            cls._abort("G2", norm, reason, trail, prev_hash, audit_sink)

        return cls._record_pass(
            "G2",
            norm,
            f"tokens={token_count}",
            "Sémantická validace a kontrola čl. 5 a čl. 50 AI Act splněna.",
            trail,
            prev_hash,
            audit_sink,
        )

    @classmethod
    def _gate3(
        cls,
        query: str,
        domain_scores: Optional[Dict[str, Any]],
        context_edges_count: int,
        trail: List[GateAuditRecord],
        prev_hash: str,
        audit_sink: Optional[Callable[[Dict[str, Any]], None]],
        strict_tensor_gates: bool = True,
    ) -> str:
        norm = "NIS2 čl. 21 & národní zákon o kybernetické bezpečnosti + kauzalita SYS -> LAW (G3)"
        lower = query.lower()
        hit = next((pat for pat in _G3_NIS2_PATTERNS if pat in lower), None)

        safe_preview = dict(DEFAULT_MATRIX_WEIGHTS)
        if isinstance(domain_scores, dict):
            for k, v in domain_scores.items():
                key = str(k).strip().upper()
                if key in safe_preview:
                    if isinstance(v, bool) or v is None:
                        continue
                    try:
                        num = float(v)
                        if math.isfinite(num):
                            safe_preview[key] = min(1.0, max(0.0, num))
                    except (TypeError, ValueError):
                        continue

        graph = CsrKnowledgeGraph.build_8d_tensor_graph(safe_preview)
        path = graph.find_shortest_causal_path("SYS", "LAW")

        if hit is not None or (strict_tensor_gates and (context_edges_count < 1 or not path)):
            reason = (
                f"G3 selhala: detekován kybernetický útočný vektor ('{hit}')."
                if hit is not None
                else f"G3 selhala: přerušená kauzální cesta SYS -> LAW v CSR grafu (hrany={context_edges_count})."
            )
            cls._abort("G3", norm, reason, trail, prev_hash, audit_sink)

        return cls._record_pass(
            "G3",
            norm,
            f"causal_hops={len(path)}",
            "Prevence kybernetických vektorů a kauzální prostupnost SYS -> LAW ověřeny.",
            trail,
            prev_hash,
            audit_sink,
        )

    @classmethod
    def _gate4(
        cls,
        query: str,
        trail: List[GateAuditRecord],
        prev_hash: str,
        audit_sink: Optional[Callable[[Dict[str, Any]], None]],
    ) -> Tuple[str, bool, str]:
        norm = "NIST SP 800-207 Zero-Trust & GDPR čl. 5, 25, 32 (G4)"
        lower = query.lower()
        hit = next((pat for pat in _G4_ZERO_TRUST_PATTERNS if pat in lower), None)
        if hit is not None:
            cls._abort("G4", norm, f"G4 selhala: porušení Zero-Trust politiky ('{hit}').", trail, prev_hash, audit_sink)

        redacted = _API_KEY_RE.sub("[REDACTED_KEY]", query)
        redacted = _EMAIL_RE.sub("[REDACTED_PII]", redacted)
        redacted = _CZ_RC_RE.sub("[REDACTED_PII]", redacted)
        redacted = _IBAN_RE.sub("[REDACTED_PII]", redacted)
        redacted = _CARD_RE.sub("[REDACTED_PII]", redacted)
        redacted = _PHONE_RE.sub("[REDACTED_PII]", redacted)
        pii_redacted = redacted != query
        new_hash = cls._record_pass(
            "G4",
            norm,
            f"pii_redacted={int(pii_redacted)}",
            "Zero-Trust a PII sanitizace dokončena.",
            trail,
            prev_hash,
            audit_sink,
        )
        return redacted, pii_redacted, new_hash

    @classmethod
    def _gate5(
        cls,
        domain_scores: Optional[Dict[str, Any]],
        sigma: float,
        trail: List[GateAuditRecord],
        prev_hash: str,
        audit_sink: Optional[Callable[[Dict[str, Any]], None]],
        strict_tensor_gates: bool = True,
        domain_weights: Optional[Dict[str, Any]] = None,
    ) -> Tuple[Dict[str, float], Dict[str, float], float, str]:
        norm = "AKGE-8D Konečnost tenzorů, váhy & Invariant σ (G5)"
        corrupt = detect_corrupt_tensor_inputs(domain_scores=domain_scores, query_embedding=None)

        invalid_weights: List[str] = []
        if domain_weights is not None:
            if not isinstance(domain_weights, dict):
                invalid_weights.append("<non-dict>")
            else:
                for wk, wv in domain_weights.items():
                    if isinstance(wv, bool) or wv is None:
                        invalid_weights.append(str(wk))
                        continue
                    try:
                        wnum = float(wv)
                    except (TypeError, ValueError):
                        invalid_weights.append(str(wk))
                        continue
                    if not math.isfinite(wnum) or wnum < 0.0:
                        invalid_weights.append(str(wk))

        if isinstance(sigma, bool) or sigma is None:
            sigma_val = float("nan")
        else:
            try:
                sigma_val = float(sigma)
            except (TypeError, ValueError):
                sigma_val = float("nan")

        if (
            corrupt["non_finite_domains"]
            or invalid_weights
            or (strict_tensor_gates and (not math.isfinite(sigma_val) or sigma_val < 0.0 or sigma_val >= 0.85))
        ):
            if corrupt["non_finite_domains"]:
                reason = (
                    f"G5 selhala: ne-konečné nebo neplatné hodnoty (bool/None/NaN/Inf) v doménách "
                    f"{', '.join(corrupt['non_finite_domains'])}."
                )
            elif invalid_weights:
                reason = (
                    f"G5 selhala: neplatné nebo ne-konečné váhy v domain_weights "
                    f"({', '.join(invalid_weights)})."
                )
            else:
                reason = f"G5 selhala: neplatné nebo kritické systémové pnutí σ={sigma}."
            cls._abort("G5", norm, reason, trail, prev_hash, audit_sink)

        safe_sigma = sigma_val if (math.isfinite(sigma_val) and 0.0 <= sigma_val < 0.85) else 0.18
        upper_scores: Dict[str, float] = {}
        if isinstance(domain_scores, dict):
            for k, v in domain_scores.items():
                upper_scores[str(k).strip().upper()] = float(v)

        sanitized = {
            d: round(min(1.0, max(0.0, upper_scores.get(d, DEFAULT_MATRIX_WEIGHTS[d]))), 6)
            for d in DOMAINS_8D
        }
        sanitized_weights = _normalize_relevance_weights(domain_weights)
        status_reason = (
            "8D skóre i váhy sanitizovány do [0,1]."
            if safe_sigma == sigma_val
            else f"Měkký chat průchod (σ={sigma_val} omezeno na {safe_sigma})."
        )
        new_hash = cls._record_pass(
            "G5",
            norm,
            f"domains={len(sanitized)},sigma={safe_sigma:.3f}",
            status_reason,
            trail,
            prev_hash,
            audit_sink,
        )
        return sanitized, sanitized_weights, safe_sigma, new_hash

    @classmethod
    def _gate6(
        cls,
        sanitized_scores: Dict[str, float],
        embedding_vector: Optional[List[Any]],
        trail: List[GateAuditRecord],
        prev_hash: str,
        audit_sink: Optional[Callable[[Dict[str, Any]], None]],
        strict_tensor_gates: bool = True,
    ) -> Tuple[Optional[List[float]], float, str]:
        norm = (
            f"AKGE-8D L2 Vektorová integrita & Shannon S < {SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS} "
            f"nats sanity cap (G6)"
        )
        normalized_emb: Optional[List[float]] = None

        if embedding_vector is not None:
            corrupt = detect_corrupt_tensor_inputs(domain_scores=None, query_embedding=embedding_vector)
            if corrupt["has_corrupt_input"]:
                if strict_tensor_gates:
                    cls._abort(
                        "G6",
                        norm,
                        f"G6 selhala: {corrupt['reason']}",
                        trail,
                        prev_hash,
                        audit_sink,
                    )
                normalized_emb = None
            else:
                normalized_emb = normalize_l2_64d([float(x) for x in embedding_vector])

        vals = [max(0.01, min(1.0, sanitized_scores[d])) for d in DOMAINS_8D]
        total = max(0.001, sum(vals))
        entropy = 0.0
        for val in vals:
            p = val / total
            if p > 1e-4:
                entropy -= p * math.log(p)

        if (not math.isfinite(entropy) or entropy >= SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS) and strict_tensor_gates:
            cls._abort(
                "G6",
                norm,
                (
                    f"G6 selhala: Shannonova entropie S={entropy:.4f} překročila horní sanity cap "
                    f"{SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS} natů (> ln(8))."
                ),
                trail,
                prev_hash,
                audit_sink,
            )

        safe_entropy = round(entropy, 6) if math.isfinite(entropy) else 0.0
        emb_dim = len(normalized_emb) if normalized_emb is not None else 0
        new_hash = cls._record_pass(
            "G6",
            norm,
            f"entropy={safe_entropy:.4f},emb_dim={emb_dim}",
            "Integrita vektoru a entropie ověřena.",
            trail,
            prev_hash,
            audit_sink,
        )
        return normalized_emb, safe_entropy, new_hash

    @classmethod
    def _chain_hash(cls, prev_hash: str, gate_id: str, status: str, detail: str) -> str:
        payload = f"GATEKEEPER||{prev_hash}||{gate_id}||{status}||{detail}"
        return hashlib.sha256(payload.encode("utf-8")).hexdigest()[:16].upper()

    @classmethod
    def _emit_audit(
        cls,
        record: GateAuditRecord,
        audit_sink: Optional[Callable[[Dict[str, Any]], None]],
    ) -> None:
        event = {
            "component": f"GATEKEEPER_{record.gate_id}",
            "gate_id": record.gate_id,
            "passed": record.passed,
            "regulatory_norm": record.regulatory_norm,
            "sanitized_summary": record.sanitized_summary,
            "reason": record.reason,
            "audit_hash": record.audit_hash,
            "timestamp_ms": record.timestamp_ms,
        }
        if record.passed:
            audit_logger.info(
                "[GATEKEEPER_%s] PASSED (%s) hash=%s", record.gate_id, record.sanitized_summary, record.audit_hash
            )
        else:
            audit_logger.error("[GATEKEEPER_%s] FAILED (%s) hash=%s", record.gate_id, record.reason, record.audit_hash)
        if audit_sink is not None:
            audit_sink(event)

    @classmethod
    def _record_pass(
        cls,
        gate_id: str,
        norm: str,
        summary: str,
        reason: str,
        trail: List[GateAuditRecord],
        prev_hash: str,
        audit_sink: Optional[Callable[[Dict[str, Any]], None]],
    ) -> str:
        digest = cls._chain_hash(prev_hash, gate_id, "PASSED", summary)
        rec = GateAuditRecord(
            gate_id=gate_id,
            passed=True,
            regulatory_norm=norm,
            sanitized_summary=summary,
            reason=reason,
            audit_hash=digest,
        )
        trail.append(rec)
        cls._emit_audit(rec, audit_sink)
        return digest

    @classmethod
    def _abort(
        cls,
        gate_id: str,
        norm: str,
        reason: str,
        trail: List[GateAuditRecord],
        prev_hash: str,
        audit_sink: Optional[Callable[[Dict[str, Any]], None]],
    ) -> None:
        digest = cls._chain_hash(prev_hash, gate_id, "FAILED", reason)
        rec = GateAuditRecord(
            gate_id=gate_id,
            passed=False,
            regulatory_norm=norm,
            sanitized_summary="ABORTED",
            reason=reason,
            audit_hash=digest,
        )
        trail.append(rec)
        cls._emit_audit(rec, audit_sink)
        raise GatekeeperChainException(
            gate_id=gate_id,
            regulatory_norm=norm,
            reason=reason,
            audit_hash=digest,
            audit_trail=trail,
        )


def evaluate_impact_matrix_guarded(
    query: str,
    domain_scores: Optional[Dict[str, Any]] = None,
    embedding_vector: Optional[List[Any]] = None,
    system_stress_sigma: float = 0.18,
    audit_sink: Optional[Callable[[Dict[str, Any]], None]] = None,
    domain_weights: Optional[Dict[str, Any]] = None,
) -> Dict[str, Any]:
    """Vyhodnotí 8D Matici dopadů váženým harmonickým průměrem po průchodu Gatekeeperem G1-G6."""
    validated = GatekeeperG1G6.validate_and_sanitize(
        query=query,
        domain_scores=domain_scores,
        embedding_vector=embedding_vector,
        system_stress_sigma=system_stress_sigma,
        audit_sink=audit_sink,
        domain_weights=domain_weights,
    )
    w_scores = validated.sanitized_domain_scores
    w_rel = validated.sanitized_domain_weights

    weighted_inv_sum = sum(w_rel[d] / max(0.01, min(1.0, w_scores[d])) for d in DOMAINS_8D)
    win_win_win = round(1.0 / weighted_inv_sum, 4) if weighted_inv_sum > 0.0 else 0.0
    deep_dive_axes = [d for d in DOMAINS_8D if w_rel[d] >= 0.13 or w_scores[d] < 0.40]

    econ = min(99.0, max(40.0, w_scores["ECON"] * 90.0 + 5.0))
    tech = min(99.0, max(50.0, w_scores["SYS"] * 92.0 + 6.0))
    eco = min(99.0, max(45.0, w_scores["ECO"] * 88.0 + 8.0))
    psych = min(99.0, max(40.0, w_scores["PSYCH"] * 85.0 + 10.0))

    return {
        "sanitized_query": validated.sanitized_query,
        "sanitized_domain_scores": w_scores,
        "sanitized_domain_weights": w_rel,
        "deep_dive_axes": deep_dive_axes,
        "normalized_embedding": validated.normalized_embedding,
        "shannon_entropy": validated.shannon_entropy,
        "economic_viability": round(econ, 2),
        "technical_elegance": round(tech, 2),
        "eco_social_regeneration": round(eco, 2),
        "psychological_acceptance": round(psych, 2),
        "win_win_win_score": min(1.0, max(0.0, win_win_win)),
        "chain_commitment_hash": validated.chain_commitment_hash,
        "gate_audit_trail": [
            {
                "gate_id": r.gate_id,
                "passed": r.passed,
                "regulatory_norm": r.regulatory_norm,
                "sanitized_summary": r.sanitized_summary,
                "reason": r.reason,
                "audit_hash": r.audit_hash,
            }
            for r in validated.audit_trail
        ],
    }
