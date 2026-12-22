from __future__ import annotations
from datetime import datetime, timezone
from typing import List, Optional, Dict, Any
from pydantic import BaseModel, ConfigDict, Field, EmailStr, field_validator

# ==========================================================
# User & Auth Schémata
# ==========================================================

class UserBase(BaseModel):
    username: str
    email: EmailStr

class UserCreate(UserBase):
    password: str

class UserLogin(BaseModel):
    username: str
    password: str

class GoogleAuthRequest(BaseModel):
    id_token: str

class Token(BaseModel):
    access_token: str
    token_type: str = "bearer"
    username: str
    role: str

class UserProfileUpdate(BaseModel):
    avatar_url: Optional[str] = None
    birth_date: Optional[datetime] = None
    bio: Optional[str] = None
    preferences_json: Optional[Dict[str, Any]] = None

class UserProfileResponse(BaseModel):
    id: str
    user_id: str
    username: str
    email: str
    avatar_url: Optional[str]
    birth_date: Optional[datetime]
    bio: Optional[str]
    preferences_json: Dict[str, Any]
    role: str
    created_at: datetime

# ==========================================================
# Mobilní Synchronizační Schémata (Mobile API Gateway Sync)
# ==========================================================

class SyncMessageItem(BaseModel):
    id: int
    idempotency_key: Optional[str] = None
    role: str
    content: str
    cognitive_process: Optional[str] = ""
    follow_up_questions: Optional[str] = ""
    val_sys: float = 0.5
    val_econ: float = 0.5
    val_psych: float = 0.5
    val_eco: float = 0.5
    val_law: float = 0.5
    val_sec: float = 0.5
    val_phys: float = 0.5
    val_soc: float = 0.5
    composite_score: float = 0.5
    domain: str = "SYSTEMS_INTELLIGENCE"
    attached_image_path: Optional[str] = None
    timestamp: int = Field(default_factory=lambda: int(datetime.now(timezone.utc).timestamp() * 1000))
    defense_tier: str = "UNVERIFIED"
    defense_notes: Optional[str] = ""
    q_omnis_index: float = 0.5
    quality_tier: str = "UNVERIFIED"
    confidence_score: float = 0.5
    reliability_status: str = "UNKNOWN"
    is_glitch_triggered: bool = False
    topological_diagnostic: Optional[str] = ""
    audit_commitment_hash: Optional[str] = None
    proof_of_necessity: Optional[str] = ""
    suggested_clarifications: Optional[str] = ""
    thread_id: str = "thread_main"
    thread_title: str = "Hlavní vlákno"
    user_name: str = "operator"

class SyncMessagesRequest(BaseModel):
    messages: List[SyncMessageItem] = Field(default_factory=list)
    records: Optional[List[SyncMessageItem]] = None
    client_version: Optional[str] = "4.5.0"
    device_id: Optional[str] = None

class SyncMessagesResponse(BaseModel):
    synced_count: int
    status: str = "SUCCESS"
    message: str
    timestamp: int = Field(default_factory=lambda: int(datetime.now().timestamp() * 1000))

class SyncMemoryItem(BaseModel):
    id: int
    idempotency_key: Optional[str] = None
    content: Optional[str] = ""
    title: Optional[str] = None
    summary: Optional[str] = None
    embedding_64: Optional[List[float]] = None
    domain: str = "SYSTEMS_INTELLIGENCE"
    val_sys: float = 0.5
    val_econ: float = 0.5
    val_psych: float = 0.5
    val_eco: float = 0.5
    val_law: float = 0.5
    val_sec: float = 0.5
    val_phys: float = 0.5
    val_soc: float = 0.5
    importance_score: float = 1.0
    timestamp: int = Field(default_factory=lambda: int(datetime.now(timezone.utc).timestamp() * 1000))
    user_name: str = "operator"

class SyncMemoryRequest(BaseModel):
    fragments: List[SyncMemoryItem] = Field(default_factory=list)
    client_version: Optional[str] = "4.5.0"

class SyncMemoryResponse(BaseModel):
    synced_count: int
    status: str = "SUCCESS"
    message: str

class SyncTelemetryItem(BaseModel):
    level: str
    tag: str
    message: str
    metadata_json: Optional[str] = "{}"
    timestamp: int = Field(default_factory=lambda: int(datetime.now(timezone.utc).timestamp() * 1000))

class SyncTelemetryRequest(BaseModel):
    logs: List[SyncTelemetryItem] = Field(default_factory=list)
    client_version: Optional[str] = "4.5.0"

class SyncTelemetryResponse(BaseModel):
    synced_count: int
    status: str = "SUCCESS"

class HealthCheckResponse(BaseModel):
    status: str
    database: Dict[str, Any]
    service: str = "O.M.N.I.S. Core Gateway"
    version: str = "4.5.0"
    timestamp: int = Field(default_factory=lambda: int(datetime.now().timestamp() * 1000))

# ==========================================================
# Self-Healing & Prompt Logic Korekční Schémata
# ==========================================================

class PromptCorrectionRecord(BaseModel):
    original_prompt: str
    detected_inconsistencies: List[str] = Field(default_factory=list)
    corrected_prompt: str
    confidence_score: float = Field(default=0.95, ge=0.0, le=1.0)
    prompt_health_index: float = Field(default=98.5, ge=0.0, le=100.0)
    healing_actions_applied: List[str] = Field(default_factory=list)
    requires_user_authorization: bool = False

class SelfHealingRequest(BaseModel):
    prompt: str = Field(..., min_length=1, max_length=16000)
    domain: Optional[str] = Field(default="SYSTEMS_INTELLIGENCE", max_length=64)
    user_role: Optional[str] = Field(default="ADMIN_OPERATOR", max_length=32)

class SelfHealingResponse(BaseModel):
    status: str = "SUCCESS"
    correction: PromptCorrectionRecord
    timestamp: int = Field(default_factory=lambda: int(datetime.now().timestamp() * 1000))

# ==========================================================
# Co-Synthesis & Pre-Execution Analysis Schémata
# ==========================================================

class CoSynthesisRequest(BaseModel):
    query: str = Field(..., min_length=1, max_length=16000)
    ontology_domain: Optional[str] = Field(default="SYSTEMS_INTELLIGENCE", max_length=64)
    user_role: Optional[str] = Field(default="ADMIN_OPERATOR", max_length=32)

class CoSynthesisResponse(BaseModel):
    status: str = "SUCCESS"
    original_query: str
    detected_gaps: List[str]
    cascade_preview: Dict[str, Any]
    completion_proposals: List[Dict[str, str]]
    timestamp: int = Field(default_factory=lambda: int(datetime.now().timestamp() * 1000))

# ==========================================================
# Epistemic & Knowledge Expansion Schémata
# ==========================================================

class KnowledgeNodeSchema(BaseModel):
    id: str
    domain: str
    semantic_core: str
    confidence_score: float
    usage_count: int
    created_at: datetime

class LatentCausalStateResponse(BaseModel):
    detected_domain_name: str
    active_persona: str
    betti_number_beta1: int
    percolation_index_pc: float
    is_percolation_critical: bool
    system_entropy: float
    learned_nodes: List[KnowledgeNodeSchema] = Field(default_factory=list)
    hidden_causal_links: List[Dict[str, Any]]
    butterfly_effect_chains: List[Dict[str, Any]]
    pon_iceberg: Dict[str, Any]

# ==========================================================
# Thread & Message Persistence Schémata (pro backend/main.py)
# ==========================================================

class ChatMessage(BaseModel):
    role: str
    content: str
    cognitive_thoughts: Optional[str] = None
    follow_up_questions: Optional[Any] = None
    timestamp: Optional[int] = None

class MessageSchema(BaseModel):
    id: str
    conversation_id: Optional[str] = None
    role: str
    content: str
    cognitive_thoughts: Optional[str] = None
    follow_up_questions: Optional[Any] = None
    created_at: datetime


class ThreadCreateRequest(BaseModel):
    title: Optional[str] = "Bez názvu"
    ontology_domain: Optional[str] = "SYSTEMS_INTELLIGENCE"


class ThreadUpdateRequest(BaseModel):
    title: Optional[str] = None
    ontology_domain: Optional[str] = None


class ThreadDetailResponse(BaseModel):
    id: str
    title: str = "Bez názvu"
    ontology_domain: str = "SYSTEMS_INTELLIGENCE"
    messages: List[MessageSchema] = Field(default_factory=list)
    created_at: datetime
    updated_at: datetime


# ==========================================================
# Conversation & Memory Schémata (pro backend/memory.py)
# ==========================================================

class ConversationDetail(BaseModel):
    id: str
    title: str = "Bez názvu"
    ontology_domain: str = "SYSTEMS_INTELLIGENCE"
    created_at: datetime
    updated_at: datetime

    class Config:
        from_attributes = True


class MemoryItem(BaseModel):
    id: str
    conversation_id: Optional[str] = None
    content: str
    memory_type: str = "semantic"
    importance_score: float = 1.0
    created_at: datetime

    class Config:
        from_attributes = True


# ==========================================================
# Cognitive & Query Schémata (pro backend/cognitive.py, backend/engine.py)
# ==========================================================

class QueryRequest(BaseModel):
    query: str = Field(..., min_length=1, max_length=16000)
    conversation_id: Optional[str] = Field(default=None, max_length=128)
    ontology_domain: Optional[str] = Field(default="SYSTEMS_INTELLIGENCE", max_length=64)
    enable_thinking: Optional[bool] = False
    user_role: Optional[str] = Field(default="STANDARD_USER", max_length=32)
    experience_mode: Optional[str] = Field(default="STANDARD", max_length=32)
    eco_mode: Optional[bool] = False
    history: Optional[List[ChatMessage]] = Field(default=None, max_length=40)
    image_data: Optional[str] = Field(default=None, max_length=22_000_000)
    image_mime: Optional[str] = Field(default="image/jpeg", max_length=128)
    model: Optional[str] = Field(default=None, max_length=128)
    key_slot: Optional[str] = Field(default=None, max_length=80)
    domain_weights: Optional[Dict[str, float]] = None

    @field_validator("model", "key_slot", "conversation_id", mode="before")
    @classmethod
    def _coerce_blank_to_none(cls, v: Any) -> Any:
        if v is None:
            return None
        cleaned = str(v).strip()
        return cleaned or None

    @field_validator("domain_weights", mode="before")
    @classmethod
    def _validate_domain_weights(cls, v: Any) -> Any:
        if v is None:
            return None
        from backend.omnis_pipeline import validate_domain_weights_strict

        return validate_domain_weights_strict(v)


OmnisQueryRequest = QueryRequest


class OmnisV3ProcessRequest(BaseModel):
    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    user_input: str = Field(..., min_length=1, max_length=16000)
    model: Optional[str] = None
    key_slot: Optional[str] = None
    experience_mode: Optional[str] = "STANDARD"
    eco_mode: Optional[bool] = None

    @field_validator("model", "key_slot", "experience_mode", mode="before")
    @classmethod
    def _coerce_blank_to_none(cls, v: Any) -> Any:
        if v is None:
            return None
        cleaned = str(v).strip()
        return cleaned or None


class ImpactMatrixScores(BaseModel):
    sys: float = 0.5
    econ: float = 0.5
    psych: float = 0.5
    eco: float = 0.5
    law: float = 0.5
    sec: float = 0.5
    phys: float = 0.5
    soc: float = 0.5
    composite_score: float = 0.5
    reasoning: Optional[str] = ""


class ConsequenceForensicsSchema(BaseModel):
    horizon: str = "T+1"
    risk_index: float = 0.1
    risk_level: str = "SAFE"
    identified_vectors: List[str] = Field(default_factory=list)
    t_plus_1_systemic_drift: Optional[str] = ""
    thermodynamic_entropy_spike: Optional[str] = ""

    @field_validator("identified_vectors", mode="before")
    @classmethod
    def _coerce_vectors_to_str(cls, raw_vectors: Any) -> List[str]:
        if raw_vectors is None:
            return []
        if not isinstance(raw_vectors, list):
            return [str(raw_vectors)]
        normalized: List[str] = []
        for item in raw_vectors:
            if isinstance(item, dict):
                severity = str(item.get("severity") or "MEDIUM")
                timeline = str(item.get("cascade_timeline") or "T+1")
                domain = str(item.get("domain") or "SYSTEM")
                vector = str(item.get("vector") or item.get("description") or "")
                mitigation = str(item.get("mitigation") or "")
                text_val = f"[{severity}/{timeline}] {domain}: {vector}".strip()
                if mitigation:
                    text_val += f" -> Mitigace: {mitigation}"
                normalized.append(text_val)
            elif item is not None:
                normalized.append(str(item))
        return normalized


class CognitiveNodeMetricsSchema(BaseModel):
    entity_density_pct: float = 82.0
    entropy_val: float = 0.12
    homeostasis_pct: float = 98.0
    stochastic_branches: int = 2


class TokenUsageStats(BaseModel):
    prompt_tokens: int = 0
    completion_tokens: int = 0
    total_tokens: int = 0
    cost_usd: float = 0.0


class QueryResponse(BaseModel):
    conversation_id: str
    message_id: str
    answer: str
    cognitive_process: Optional[str] = None
    follow_up_questions: List[str] = Field(default_factory=list)
    impact_matrix: ImpactMatrixScores = Field(default_factory=ImpactMatrixScores)
    consequence_forensics: Optional[ConsequenceForensicsSchema] = None
    cognitive_node_metrics: CognitiveNodeMetricsSchema = Field(default_factory=CognitiveNodeMetricsSchema)
    token_usage: TokenUsageStats = Field(default_factory=TokenUsageStats)
    related_memories_count: int = 0
    created_at: datetime = Field(default_factory=lambda: datetime.now(timezone.utc))
    adversarial_score: Optional[float] = None
    flagged_issues: List[str] = Field(default_factory=list)


class AdversarialReviewRequest(BaseModel):
    answer: str = Field(..., min_length=1, max_length=32000)
    query: Optional[str] = Field(default="", max_length=16000)
    ontology_domain: Optional[str] = Field(default="SYSTEMS_INTELLIGENCE", max_length=64)


class AdversarialReviewResponse(BaseModel):
    vulnerabilities: List[str] = Field(default_factory=list)
    critique_summary: str = ""
    adversarial_score: float = 0.0
    flagged_issues: List[str] = Field(default_factory=list)


# ==========================================================
# Phase 4 Convergence Schémata (pro backend/phase4.py)
# ==========================================================

class ConvergenceScoreItem(BaseModel):
    economic_viability: float = 0.5
    tech_elegance: float = 0.5
    social_ecological_impact: float = 0.5
    psychological_acceptance: float = 0.5


class ConvergenceCandidateItem(BaseModel):
    candidate_id: str
    title: str
    scores: ConvergenceScoreItem = Field(default_factory=ConvergenceScoreItem)
    adversarial_vulnerabilities: List[str] = Field(default_factory=list)
    description: Optional[str] = None


class ConvergenceEvaluationRequest(BaseModel):
    candidates: List[ConvergenceCandidateItem] = Field(default_factory=list)
    minimum_threshold: float = 0.5


class ConvergenceEvaluationResponse(BaseModel):
    selected_optimal_candidate: Optional[ConvergenceCandidateItem] = None
    weighted_rankings: List[Dict[str, Any]] = Field(default_factory=list)
    status: str = "SUCCESS"


# ==========================================================
# Multi-Agent Deliberation Schémata (pro backend/multi_agent_orchestrator.py)
# ==========================================================

class AgentPerspective(BaseModel):
    agent_id: str
    agent_name: str
    role_description: str = ""
    stance: str = "SUPPORT"
    argumentation: str = ""
    confidence: float = 0.85
    key_recommendation: str = ""
    risk_factor: float = 0.2


class MultiAgentDeliberationRequest(BaseModel):
    query: str = Field(..., min_length=1, max_length=16000)
    current_answer: Optional[str] = Field(default="", max_length=32000)
    ontology_domain: Optional[str] = Field(default="SYSTEMS_INTELLIGENCE", max_length=64)


class MultiAgentDeliberationResponse(BaseModel):
    consensus_score: float
    consensus_status: str
    perspectives: List[AgentPerspective] = Field(default_factory=list)
    synthesis_action: str
    penalized_dimensions: List[str] = Field(default_factory=list)
    deliberation_summary: str = ""


# ==========================================================
# Autopoiesis Schémata (pro backend/autopoiesis.py)
# ==========================================================

class AutopoieticFeedbackRequest(BaseModel):
    message_id: str
    conversation_id: Optional[str] = None
    user_rating: int = 5
    feedback_text: Optional[str] = ""
    adjusted_matrix: Optional[ImpactMatrixScores] = None


class AutopoieticFeedbackResponse(BaseModel):
    status: str = "success"
    adaptation_delta: float = 0.0
    message: str = "Autopoietická smyčka byla aktualizována."


# ==========================================================
# Epistemic Ingestion Schémata (pro backend/epistemic.py)
# ==========================================================

class HardDataLayer(BaseModel):
    parameters: Dict[str, Any] = Field(default_factory=dict)


class SoftDataLayer(BaseModel):
    parameters: Dict[str, Any] = Field(default_factory=dict)


class EpistemicDataLayer(BaseModel):
    hard_data: HardDataLayer = Field(default_factory=HardDataLayer)
    soft_data: SoftDataLayer = Field(default_factory=SoftDataLayer)


class OmnisEntityIngestion(BaseModel):
    omnis_entity_id: str
    fundamental_purpose: str
    epistemic_data_layer: EpistemicDataLayer = Field(default_factory=EpistemicDataLayer)


from backend.security.rate_limit_guard import CascadeInferenceRequest



