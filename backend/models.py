import time
import uuid
from sqlalchemy import Column, Integer, BigInteger, String, Float, JSON, DateTime, ForeignKey, Text, Boolean, text
from sqlalchemy.dialects.postgresql import JSONB as PG_JSONB, UUID as PG_UUID
from sqlalchemy.orm import relationship, declarative_base
from sqlalchemy.sql import func

try:
    from pgvector.sqlalchemy import Vector
except ImportError:  # pragma: no cover
    Vector = None

Base = declarative_base()

_DEFAULT_8D_WEIGHTS_JSON = (
    '{"SYS":0.125,"ECON":0.125,"PSYCH":0.125,"ECO":0.125,'
    '"LAW":0.125,"SEC":0.125,"PHYS":0.125,"SOC":0.125}'
)


def _default_dimension_weights() -> dict[str, float]:
    return {
        "SYS": 0.125,
        "ECON": 0.125,
        "PSYCH": 0.125,
        "ECO": 0.125,
        "LAW": 0.125,
        "SEC": 0.125,
        "PHYS": 0.125,
        "SOC": 0.125,
    }


def _jsonb_type():
    return JSON().with_variant(PG_JSONB(), "postgresql")


def _vector_64_type():
    if Vector is not None:
        return Vector(64).with_variant(JSON(), "sqlite")
    return JSON


def _pg_uuid_type():
    return String(36).with_variant(PG_UUID(as_uuid=False), "postgresql")


class User(Base):
    __tablename__ = "users"

    id = Column(String, primary_key=True, default=lambda: str(uuid.uuid4()))
    username = Column(String(100), unique=True, index=True, nullable=False)
    email = Column(String(255), unique=True, index=True, nullable=False)
    hashed_password = Column(String(255), nullable=True)  # Null for Google users
    role = Column(String(50), default="STANDARD_USER")
    is_active = Column(Boolean, default=True)
    is_approved = Column(Boolean, default=False)
    google_id = Column(String(255), unique=True, index=True, nullable=True)
    account_status = Column(String(32), nullable=False, default="ACTIVE", server_default="ACTIVE", index=True)
    token_version = Column(Integer, nullable=False, default=1, server_default="1")
    failed_login_count = Column(Integer, nullable=False, default=0, server_default="0")
    locked_until = Column(DateTime(timezone=True), nullable=True)
    last_login_at = Column(DateTime(timezone=True), nullable=True)
    status_reason = Column(String(500), nullable=True)
    capability_scopes = Column(JSON, nullable=False, default=list)
    anonymized_at = Column(DateTime(timezone=True), nullable=True)
    created_at = Column(DateTime(timezone=True), server_default=func.now())
    updated_at = Column(DateTime(timezone=True), nullable=False, server_default=func.now(), onupdate=func.now())

    profile = relationship("UserProfile", back_populates="user", uselist=False, cascade="all, delete-orphan")
    conversations = relationship("Conversation", back_populates="user", cascade="all, delete-orphan")


class UserProfile(Base):
    __tablename__ = "user_profiles"

    id = Column(String, primary_key=True, default=lambda: str(uuid.uuid4()))
    user_id = Column(String, ForeignKey("users.id", ondelete="CASCADE"), unique=True, nullable=False)
    avatar_url = Column(String(500), nullable=True)
    birth_date = Column(DateTime(timezone=True), nullable=True)
    preferences_json = Column(JSON, default=dict)
    bio = Column(Text, nullable=True)
    updated_at = Column(DateTime(timezone=True), server_default=func.now(), onupdate=func.now())

    user = relationship("User", back_populates="profile")


class Conversation(Base):
    __tablename__ = "conversations"

    id = Column(String, primary_key=True, default=lambda: str(uuid.uuid4()))
    user_id = Column(String, ForeignKey("users.id", ondelete="CASCADE"), nullable=True)
    title = Column(String(255), nullable=False)
    ontology_domain = Column(String(100), index=True, default="SYSTEMS_INTELLIGENCE")
    created_at = Column(DateTime(timezone=True), server_default=func.now(), nullable=False)
    updated_at = Column(DateTime(timezone=True), server_default=func.now(), onupdate=func.now(), nullable=False)

    user = relationship("User", back_populates="conversations")
    messages = relationship("Message", back_populates="conversation", cascade="all, delete-orphan", order_by="Message.created_at.asc()")


class Message(Base):
    __tablename__ = "messages"

    id = Column(_pg_uuid_type(), primary_key=True, default=lambda: str(uuid.uuid4()))
    conversation_id = Column(String, ForeignKey("conversations.id", ondelete="CASCADE"), nullable=True, index=True)
    user_id = Column(String(128), nullable=False, default="operator", server_default="operator", index=True)
    thread_id = Column(String(128), nullable=False, default="thread_main", server_default="thread_main", index=True)
    thread_title = Column(String(255), nullable=False, default="Hlavni vlakno", server_default="Hlavni vlakno")
    role = Column(String(32), nullable=False)
    content = Column(Text, nullable=False)
    cognitive_thoughts = Column(Text, default="")
    cognitive_process = Column(Text, nullable=False, default="", server_default="")
    follow_up_questions = Column(JSON, nullable=False, default=list)
    composite_score = Column(Float, nullable=False, default=0.5, server_default="0.5")
    defense_tier = Column(String(32), nullable=False, default="APPROVED", server_default="APPROVED")
    domain = Column(String(64), nullable=False, default="SYSTEMS_INTELLIGENCE", server_default="SYSTEMS_INTELLIGENCE")
    audit_commitment_hash = Column(String(128), nullable=True)
    idempotency_key = Column(String(128), unique=True, nullable=True)
    timestamp_ms = Column(BigInteger, nullable=False, default=lambda: int(time.time() * 1000))
    created_at = Column(DateTime(timezone=True), server_default=func.now(), nullable=False)
    updated_at = Column(DateTime(timezone=True), server_default=func.now(), onupdate=func.now(), nullable=False)

    conversation = relationship("Conversation", back_populates="messages")


class ImpactMatrixMetric(Base):
    __tablename__ = "impact_matrix_metrics"

    id = Column(String, primary_key=True, default=lambda: str(uuid.uuid4()))
    message_id = Column(_pg_uuid_type(), ForeignKey("messages.id", ondelete="CASCADE"), nullable=False)
    conversation_id = Column(String, ForeignKey("conversations.id", ondelete="CASCADE"), nullable=False)
    sys = Column(Float, default=0.0)
    econ = Column(Float, default=0.0)
    psych = Column(Float, default=0.0)
    eco = Column(Float, default=0.0)
    law = Column(Float, default=0.0)
    sec = Column(Float, default=0.0)
    phys = Column(Float, default=0.0)
    soc = Column(Float, default=0.0)
    composite_score = Column(Float, default=0.0)
    dimension_weights = Column(
        _jsonb_type(),
        nullable=False,
        default=_default_dimension_weights,
        server_default=text(f"'{_DEFAULT_8D_WEIGHTS_JSON}'"),
    )
    deep_dive_axes = Column(
        _jsonb_type(),
        nullable=False,
        default=list,
        server_default=text("'[]'"),
    )
    reasoning = Column(Text, default="")


class VectorMemory(Base):
    __tablename__ = "vector_memories"

    id = Column(String, primary_key=True, default=lambda: str(uuid.uuid4()))
    conversation_id = Column(String, ForeignKey("conversations.id", ondelete="CASCADE"), nullable=True)
    content = Column(Text, nullable=False)
    embedding = Column(JSON, default=list)
    embedding_64 = Column(_vector_64_type(), nullable=True)
    memory_type = Column(String(50), default="semantic")
    metadata_json = Column(JSON, default=dict)
    importance_score = Column(Float, default=1.0)
    created_at = Column(DateTime(timezone=True), server_default=func.now(), nullable=False)


class OmnisSynthesis(Base):
    """Hlavní tabulka pro ukládání kognitivních syntéz O.M.N.I.S."""
    __tablename__ = "omnis_syntheses"

    id = Column(Integer, primary_key=True, index=True)
    created_at = Column(DateTime(timezone=True), server_default=func.now())

    query = Column(Text, nullable=False)
    ontology_domain = Column(String(100), index=True)

    formatted_answer = Column(Text, nullable=False)
    cognitive_process = Column(Text)
    composite_score = Column(Float)

    phase_data = Column(JSON)

    impact_matrix = relationship("ImpactMatrix", uselist=False, back_populates="synthesis", cascade="all, delete-orphan")
    risk_forensics = relationship("RiskForensics", uselist=False, back_populates="synthesis", cascade="all, delete-orphan")


class ImpactMatrix(Base):
    """8D Matice dopadů (Oktagon)"""
    __tablename__ = "impact_matrices"

    id = Column(Integer, primary_key=True)
    synthesis_id = Column(Integer, ForeignKey("omnis_syntheses.id", ondelete="CASCADE"))

    sys = Column(Float)
    econ = Column(Float)
    psych = Column(Float)
    eco = Column(Float)
    law = Column(Float)
    sec = Column(Float)
    phys = Column(Float)
    soc = Column(Float)

    reasoning = Column(Text)
    adversarial_vulnerabilities = Column(JSON)
    dimension_weights = Column(
        _jsonb_type(),
        nullable=False,
        default=_default_dimension_weights,
        server_default=text(f"'{_DEFAULT_8D_WEIGHTS_JSON}'"),
    )
    deep_dive_axes = Column(
        _jsonb_type(),
        nullable=False,
        default=list,
        server_default=text("'[]'"),
    )

    synthesis = relationship("OmnisSynthesis", back_populates="impact_matrix")


class RiskForensics(Base):
    """Prospektivní analýza rizik T+N"""
    __tablename__ = "risk_forensics"

    id = Column(Integer, primary_key=True)
    synthesis_id = Column(Integer, ForeignKey("omnis_syntheses.id", ondelete="CASCADE"))

    risk_index = Column(Float)
    risk_level = Column(String(20))
    horizon = Column(String(50))
    vectors = Column(JSON)

    synthesis = relationship("OmnisSynthesis", back_populates="risk_forensics")


# ==========================================================
# Mobilní Synchronizační Tabulky (Mobile API Gateway Sync)
# ==========================================================

class OmnisSyncMessage(Base):
    __tablename__ = "omnis_messages"

    id = Column(BigInteger().with_variant(Integer, "sqlite"), primary_key=True, autoincrement=False)
    idempotency_key = Column(String(128), unique=True, nullable=True, index=True)
    role = Column(String(50), nullable=False)
    content = Column(Text, nullable=False)
    cognitive_process = Column(Text, default="")
    follow_up_questions = Column(Text, default="")
    val_sys = Column(Float, default=0.5)
    val_econ = Column(Float, default=0.5)
    val_psych = Column(Float, default=0.5)
    val_eco = Column(Float, default=0.5)
    val_law = Column(Float, default=0.5)
    val_sec = Column(Float, default=0.5)
    val_phys = Column(Float, default=0.5)
    val_soc = Column(Float, default=0.5)
    composite_score = Column(Float, default=0.5)
    domain = Column(String(100), default="SYSTEMS_INTELLIGENCE")
    attached_image_path = Column(String(255), nullable=True)
    timestamp = Column(BigInteger, nullable=False)
    defense_tier = Column(String(50), default="APPROVED")
    defense_notes = Column(Text, default="")
    q_omnis_index = Column(Float, default=0.5)
    quality_tier = Column(String(32), default="VERIFIED")
    confidence_score = Column(Float, default=0.5)
    reliability_status = Column(String(64), default="HIGH")
    is_glitch_triggered = Column(Boolean, default=False)
    topological_diagnostic = Column(Text, default="")
    audit_commitment_hash = Column(String(128), nullable=True)
    proof_of_necessity = Column(Text, default="")
    suggested_clarifications = Column(Text, default="")
    is_synced_to_postgres = Column(Boolean, default=True)
    thread_id = Column(String(100), index=True, default="thread_main")
    thread_title = Column(String(255), default="Hlavní vlákno")
    user_name = Column(String(100), index=True, default="operator")
    synced_at = Column(DateTime(timezone=True), server_default=func.now())


class OmnisSyncMemory(Base):
    __tablename__ = "omnis_memory_records"

    id = Column(BigInteger().with_variant(Integer, "sqlite"), primary_key=True, autoincrement=False)
    idempotency_key = Column(String(128), unique=True, nullable=True, index=True)
    content = Column(Text, nullable=False)
    embedding_64 = Column(_vector_64_type(), nullable=True)
    domain = Column(String(100), default="SYSTEMS_INTELLIGENCE")
    val_sys = Column(Float, default=0.5)
    val_econ = Column(Float, default=0.5)
    val_psych = Column(Float, default=0.5)
    val_eco = Column(Float, default=0.5)
    val_law = Column(Float, default=0.5)
    val_sec = Column(Float, default=0.5)
    val_phys = Column(Float, default=0.5)
    val_soc = Column(Float, default=0.5)
    importance_score = Column(Float, default=1.0)
    timestamp = Column(BigInteger, nullable=False)
    user_name = Column(String(100), index=True, default="operator")
    synced_at = Column(DateTime(timezone=True), server_default=func.now())


class OmnisSyncTelemetry(Base):
    __tablename__ = "omnis_telemetry"

    id = Column(BigInteger().with_variant(Integer, "sqlite"), primary_key=True, autoincrement=True)
    level = Column(String(20), nullable=False)
    tag = Column(String(50), nullable=False)
    message = Column(Text, nullable=False)
    metadata_json = Column(Text, default="")
    timestamp = Column(BigInteger, nullable=False)
    created_at = Column(DateTime(timezone=True), server_default=func.now())


class SyncOutboxReceipt(Base):
    """Idempotentní potvrzení přijetí položky z Transactional Outboxu Android klienta."""
    __tablename__ = "omnis_sync_outbox_receipts"

    idempotency_key = Column(String(128), primary_key=True)
    entity_type = Column(String(64), nullable=False)
    entity_id = Column(BigInteger().with_variant(Integer, "sqlite"), nullable=False)
    session_id = Column(String(128), index=True, default="thread_main")
    caller_uid = Column(String(128), nullable=False, default="anonymous")
    received_at = Column(DateTime(timezone=True), server_default=func.now())


class AuditLog(Base):
    __tablename__ = "audit_logs"

    id = Column(String, primary_key=True, default=lambda: str(uuid.uuid4()))
    actor_email = Column(String(255), nullable=False)
    target_email = Column(String(255), nullable=False)
    action = Column(String(50), nullable=False)
    details = Column(JSON, default=dict)
    created_at = Column(DateTime(timezone=True), server_default=func.now())


class KnowledgeNode(Base):
    """Autonomně syntetizovaný znalostní uzel (AKGE-8D learned fragment)"""
    __tablename__ = "knowledge_nodes"

    id = Column(String, primary_key=True, default=lambda: str(uuid.uuid4()))
    domain = Column(String(100), index=True)
    semantic_core = Column(Text, nullable=False)
    tensor_snapshot = Column(JSON)
    confidence_score = Column(Float)
    usage_count = Column(Integer, default=0)
    created_at = Column(DateTime(timezone=True), server_default=func.now())


# ==========================================================
# FÁZE 2: Open-Source PostgreSQL 17 Modely (pgvector + ElectricSQL + ZK Ledger)
# ==========================================================

class RagMemory64D(Base):
    """64D vektorová RAG paměť s HNSW kosinovým indexem v PostgreSQL 17."""
    __tablename__ = "rag_memory_64d"

    id = Column(_pg_uuid_type(), primary_key=True, default=lambda: str(uuid.uuid4()))
    user_id = Column(String(128), nullable=False, index=True)
    thread_id = Column(String(128), nullable=False, default="thread_main", index=True)
    domain = Column(String(64), nullable=False, default="SYSTEMS_INTELLIGENCE")
    content = Column(Text, nullable=False)
    embedding = Column(_vector_64_type(), nullable=False)
    importance_score = Column(Float, nullable=False, default=1.0)
    metadata_json = Column(JSON, nullable=False, default=dict)
    idempotency_key = Column(String(128), unique=True, nullable=True, index=True)
    created_at = Column(DateTime(timezone=True), server_default=func.now(), nullable=False)
    updated_at = Column(DateTime(timezone=True), server_default=func.now(), onupdate=func.now(), nullable=False)


class TensorState8D(Base):
    """8D stavový tenzor a 28-párová korelační matice synchronizovaná přes ElectricSQL."""
    __tablename__ = "tensor_states_8d"

    id = Column(_pg_uuid_type(), primary_key=True, default=lambda: str(uuid.uuid4()))
    user_id = Column(String(128), nullable=False, index=True)
    session_id = Column(String(128), nullable=False, default="thread_main", index=True)
    val_sys = Column(Float, nullable=False, default=0.5)
    val_econ = Column(Float, nullable=False, default=0.5)
    val_psych = Column(Float, nullable=False, default=0.5)
    val_eco = Column(Float, nullable=False, default=0.5)
    val_law = Column(Float, nullable=False, default=0.5)
    val_sec = Column(Float, nullable=False, default=0.5)
    val_phys = Column(Float, nullable=False, default=0.5)
    val_soc = Column(Float, nullable=False, default=0.5)
    correlation_tensor_28 = Column(JSON, nullable=False, default=list)
    dimension_weights = Column(
        _jsonb_type(),
        nullable=False,
        default=_default_dimension_weights,
        server_default=text(f"'{_DEFAULT_8D_WEIGHTS_JSON}'"),
    )
    deep_dive_axes = Column(
        _jsonb_type(),
        nullable=False,
        default=list,
        server_default=text("'[]'"),
    )
    system_stress_sigma = Column(Float, nullable=False, default=0.0)
    shannon_entropy = Column(Float, nullable=False, default=0.0)
    percolation_active = Column(Boolean, nullable=False, default=False)
    priority_profile = Column(String(64), nullable=False, default="Balanced Core")
    state_hash = Column(String(128), nullable=False)
    idempotency_key = Column(String(128), unique=True, nullable=True, index=True)
    created_at = Column(DateTime(timezone=True), server_default=func.now(), nullable=False)
    updated_at = Column(DateTime(timezone=True), server_default=func.now(), onupdate=func.now(), nullable=False)


class GoalRecord(Base):
    """Uživatelské a systémové cíle synchronizované obousměrně přes ElectricSQL."""
    __tablename__ = "goals"

    id = Column(_pg_uuid_type(), primary_key=True, default=lambda: str(uuid.uuid4()))
    user_id = Column(String(128), nullable=False, index=True)
    title = Column(String(500), nullable=False)
    description = Column(Text, nullable=False, default="")
    status = Column(String(64), nullable=False, default="ACTIVE", index=True)
    priority = Column(Integer, nullable=False, default=3)
    progress = Column(Float, nullable=False, default=0.0)
    tasks_json = Column(JSON, nullable=False, default=list)
    idempotency_key = Column(String(128), unique=True, nullable=True, index=True)
    created_at = Column(DateTime(timezone=True), server_default=func.now(), nullable=False)
    updated_at = Column(DateTime(timezone=True), server_default=func.now(), onupdate=func.now(), nullable=False)


class RagFragmentRecord(Base):
    """Fragmenty RAG paměti pro ElectricSQL Shape synchronizaci na Android Edge."""
    __tablename__ = "rag_fragments"

    id = Column(_pg_uuid_type(), primary_key=True, default=lambda: str(uuid.uuid4()))
    user_id = Column(String(128), nullable=False, index=True)
    thread_id = Column(String(128), nullable=False, default="thread_main", index=True)
    domain = Column(String(64), nullable=False, default="SYSTEMS_INTELLIGENCE")
    title = Column(String(255), nullable=False, default="")
    summary = Column(Text, nullable=False, default="")
    importance_score = Column(Float, nullable=False, default=1.0)
    embedding_json = Column(JSON, nullable=False, default=list)
    idempotency_key = Column(String(128), unique=True, nullable=True, index=True)
    created_at = Column(DateTime(timezone=True), server_default=func.now(), nullable=False)
    updated_at = Column(DateTime(timezone=True), server_default=func.now(), onupdate=func.now(), nullable=False)


class ZkAuditLedgerEntry(Base):
    """
    Striktě append-only kryptografický auditní řetězec (SHA-256 Chain).
    V PostgreSQL 17 je chráněn triggery trg_zk_audit_ledger_before_insert a trg_zk_audit_ledger_immutable.
    """
    __tablename__ = "zk_audit_ledger"

    seq_id = Column(BigInteger().with_variant(Integer, "sqlite"), primary_key=True, autoincrement=True)
    entry_id = Column(_pg_uuid_type(), unique=True, nullable=False, default=lambda: str(uuid.uuid4()))
    user_id = Column(String(128), nullable=False, index=True)
    query_hash = Column(String(64), nullable=False)
    r_systemic = Column(Float, nullable=False)
    tier = Column(String(32), nullable=False)
    nonce = Column(String(64), nullable=False)
    override_active = Column(Boolean, nullable=False, default=False)
    prev_hash = Column(String(64), nullable=False, default="GENESIS")
    commitment_hash = Column(String(64), unique=True, nullable=False)
    payload_json = Column(JSON, nullable=False, default=dict)
    created_at = Column(DateTime(timezone=True), server_default=func.now(), nullable=False)


# ==========================================================
# Server Vault & Dynamic Remote Configuration (Zero-Secret Client)
# ==========================================================

class SecretVaultEntry(Base):
    """Obálkově šifrované API a servisní klíče uložené v PostgreSQL 17."""
    __tablename__ = "secret_vault"

    id = Column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    slot_name = Column(String(100), unique=True, nullable=False, index=True)
    provider = Column(String(50), nullable=False, index=True)
    encrypted_value = Column(Text, nullable=False)
    masked_preview = Column(String(64), nullable=False)
    endpoint_url = Column(String(500), nullable=True)
    is_active = Column(Boolean, nullable=False, default=True)
    priority = Column(Integer, nullable=False, default=100)
    status = Column(String(40), nullable=False, default="ACTIVE")
    fail_count = Column(Integer, nullable=False, default=0)
    success_count = Column(Integer, nullable=False, default=0)
    last_http_status = Column(Integer, nullable=True)
    last_error = Column(Text, nullable=True)
    rotated_by = Column(String(255), nullable=True)
    last_tested_at = Column(DateTime(timezone=True), nullable=True)
    created_at = Column(DateTime(timezone=True), server_default=func.now(), nullable=False)
    updated_at = Column(DateTime(timezone=True), server_default=func.now(), onupdate=func.now(), nullable=False)


class RuntimeConfigEntry(Base):
    """Centrální dynamická konfigurace (feature flagy, minimální verze, kvóty, mapa endpointů)."""
    __tablename__ = "runtime_config"

    key = Column(String(128), primary_key=True)
    value_json = Column(JSON, nullable=False, default=dict)
    description = Column(Text, nullable=False, default="")
    is_public_preauth = Column(Boolean, nullable=False, default=False)
    updated_by = Column(String(255), nullable=True)
    version = Column(Integer, nullable=False, default=1)
    updated_at = Column(DateTime(timezone=True), server_default=func.now(), onupdate=func.now(), nullable=False)


class ModelRegistryEntry(Base):
    """Katalog AI modelů, schopností a směrovacích pravidel řízený ze serveru."""
    __tablename__ = "model_registry"

    model_id = Column(String(128), primary_key=True)
    provider = Column(String(50), nullable=False, index=True)
    display_name = Column(String(128), nullable=False)
    tier = Column(String(32), nullable=False, default="eco")
    capabilities_json = Column(JSON, nullable=False, default=list)
    allowed_roles_json = Column(JSON, nullable=False, default=list)
    priority = Column(Integer, nullable=False, default=100)
    max_tokens = Column(Integer, nullable=False, default=4096)
    is_enabled = Column(Boolean, nullable=False, default=True)
    is_available = Column(Boolean, nullable=False, default=True)
    availability_reason = Column(String(255), nullable=True)
    last_verified_at = Column(DateTime(timezone=True), nullable=True)
    is_default_eco = Column(Boolean, nullable=False, default=False)
    is_default_pro = Column(Boolean, nullable=False, default=False)
    updated_at = Column(DateTime(timezone=True), server_default=func.now(), onupdate=func.now(), nullable=False)


class PromptPolicyEntry(Base):
    """Verzované systémové prompty, 8D persony a bezpečnostní/OCR politiky."""
    __tablename__ = "prompt_policies"

    policy_key = Column(String(128), primary_key=True)
    category = Column(String(50), nullable=False, index=True)
    title = Column(String(255), nullable=False)
    content_text = Column(Text, nullable=False, default="")
    config_json = Column(JSON, nullable=False, default=dict)
    version = Column(Integer, nullable=False, default=1)
    is_active = Column(Boolean, nullable=False, default=True)
    min_role = Column(String(50), nullable=False, default="STANDARD_USER")
    updated_by = Column(String(255), nullable=True)
    updated_at = Column(DateTime(timezone=True), server_default=func.now(), onupdate=func.now(), nullable=False)

