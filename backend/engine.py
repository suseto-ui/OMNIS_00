from dataclasses import asdict, is_dataclass
from typing import Any
from fastapi import APIRouter, Depends
from sqlalchemy.ext.asyncio import AsyncSession

from backend.auth_router import get_current_user
from backend.database import get_db, is_mock_session, set_pg_rls_context
from backend.gemini.prompt_engine import PromptEngine
from backend.latent_causal_engine import LatentCausalEngine, LatentCausalState
from backend.models import User
from backend.gateway.gatekeeper import classify_entropy_status
from backend.omnis_pipeline import (
    ORTHOGONAL_8D_DEFINITIONS,
    PERCOLATION_THRESHOLD_PC,
    PROMPT_POLICY_8D_V46_KEY,
    W_MIN_DOMAIN_WEIGHT,
    assemble_omnis_cognitive_cycle,
)
from backend.risk_forensics import ConsequenceRiskAnalyzer
from backend.schemas import (
    CoSynthesisRequest,
    CoSynthesisResponse,
    PromptCorrectionRecord,
    QueryRequest,
    SelfHealingRequest,
    SelfHealingResponse,
)

engine_router = APIRouter(prefix="/api/omnis", tags=["OMNIS 5-Phase Engine"])


def _serialize_model(obj: Any) -> Any:
    if obj is None:
        return None
    if hasattr(obj, "model_dump"):
        return obj.model_dump()
    if is_dataclass(obj) and not isinstance(obj, type):
        return asdict(obj)
    return obj


@engine_router.post("/synthesize-5phases")
async def synthesize_five_phases(
    request: QueryRequest,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> dict:
    """
    Vykoná a vrátí detailní rozpad všech 5 fází kognitivního cyklu O.M.N.I.S.
    s váženou 8D ortogonální rovinou a prospektivní forenzní analýzou rizik (T+1 až T+N).
    """
    await set_pg_rls_context(db, str(current_user.id), current_user.role)

    output = await assemble_omnis_cognitive_cycle(
        raw_query=request.query,
        ontology_domain=request.ontology_domain,
        db=db,
        domain_weights=request.domain_weights,
    )
    if not is_mock_session(db):
        try:
            await db.commit()
        except Exception:
            await db.rollback()
            raise

    p5_serialized = _serialize_model(output.phase5)

    return {
        "status": "success",
        "ontology_domain": request.ontology_domain,
        "query": request.query,
        "phase1": _serialize_model(output.phase1),
        "phase2": _serialize_model(output.phase2),
        "phase3": _serialize_model(output.phase3),
        "phase4": _serialize_model(output.phase4),
        "phase5": p5_serialized,
        "risk_forensics": _serialize_model(output.risk_forensics),
        "prompt_correction": output.prompt_correction,
        "formatted_answer": output.formatted_answer,
        "cognitive_process": output.cognitive_process,
        "follow_up_questions": output.follow_up_questions,
        "composite_score": output.composite_score,
        # Nová pole pro snadný přístup z UI (Android/Web) bez rozbití stávajících klientů
        "deep_dive_axes": p5_serialized.get("deep_dive_axes", []) if isinstance(p5_serialized, dict) else [],
        "marginal_axes": output.phase2.marginal_axes,
        "dimension_weights": p5_serialized.get("dimension_weights", {}) if isinstance(p5_serialized, dict) else {},
        "system_entropy": round(output.system_entropy, 6),
        "entropy_status": classify_entropy_status(output.system_entropy),
        "w_min": W_MIN_DOMAIN_WEIGHT,
        "percolation_threshold_pc": PERCOLATION_THRESHOLD_PC,
        "prompt_policy_key": PROMPT_POLICY_8D_V46_KEY,
        "orthogonal_definitions": ORTHOGONAL_8D_DEFINITIONS,
    }


@engine_router.post("/self-heal-prompt", response_model=SelfHealingResponse)
async def self_heal_prompt(
    req: SelfHealingRequest,
    _current_user: User = Depends(get_current_user),
) -> SelfHealingResponse:
    """
    Vykoná real-time self-healing analýzu promptu, detekuje anomálie a vrátí zkororigovaný prompt.
    """
    result = PromptEngine.analyze_and_heal_prompt(req.prompt, req.domain or "SYSTEMS_INTELLIGENCE")
    record = PromptCorrectionRecord(**result)
    return SelfHealingResponse(status="SUCCESS", correction=record)


@engine_router.post("/co-synthesize-input", response_model=CoSynthesisResponse)
async def co_synthesize_input(
    req: CoSynthesisRequest,
    _current_user: User = Depends(get_current_user),
) -> CoSynthesisResponse:
    """
    Vykoná před-exekuční rozbor vstupu operátora, predikuje T+1/T+2/T+3 kaskádu dopadů v 8D
    a navrhne 3 varianty spoludoplnění podle nové ortogonální 8D metodiky.
    """
    domain = req.ontology_domain or "SYSTEMS_INTELLIGENCE"
    raw_query = req.query.strip()

    analyzer = ConsequenceRiskAnalyzer(
        primary_payload={"query": raw_query},
        domain_context={"ontology_domain": domain},
    )
    forensics = analyzer.evaluate_cascade_effects()

    gaps = []
    if len(raw_query.split()) < 6:
        gaps.append("Dotaz má nízkou sémantickou hustotu – chybí specifikace cílů a omezení.")
    if "?" not in raw_query and not raw_query.startswith("Navrhni") and not raw_query.startswith("Vytvoř"):
        gaps.append("Chybí explicitní vyžadovaný formát výstupu (artefakt vs. kognitivní syntéza).")

    proposals = [
        {
            "id": "prop_transdisciplinary",
            "title": "8D Ortogonální hloubkový ponor",
            "addition": (
                f"{raw_query}\n"
                f"[Požadavek: Proveď hluboký ponor napříč 8 ortogonálními osami "
                f"(SYS, ECON, PSYCH, ECO, LAW, SEC, PHYS, SOC) pro doménu {domain}. "
                f"Každý aktivní řez musí dodržet strukturu: [Diagnóza / Riziko] -> [Mechanismus] -> [Opatření / Invariant]. "
                f"Nevymýšlej nesouvisející obory; okrajové osy shrň jedním ostrým kontrolním řádkem.]"
            ),
        },
        {
            "id": "prop_security_governance",
            "title": "Bezpečnostní & Regulatorní (EU AI Act & Zero-Trust)",
            "addition": (
                f"{raw_query}\n"
                "[Požadavek: Vynutit Zero-Trust verifikaci, auditní otisk CommitmentHash a soulad s EU AI Act čl. 13 a 14.]"
            ),
        },
        {
            "id": "prop_deterministic_action",
            "title": "Exekuční & Artefaktová (Win-Win-Win Akční plán)",
            "addition": (
                f"{raw_query}\n"
                "[Požadavek: Vygenerovat okamžitě spustitelný artefakt a akční milníky s poměrem úsilí k páce 1:10.]"
            ),
        },
    ]

    cascade_preview = {
        "risk_index": forensics.risk_index,
        "risk_level": forensics.risk_level,
        "cascades_order_1": [asdict(c) for c in forensics.cascades_order_1],
        "cascades_order_2": [asdict(c) for c in forensics.cascades_order_2],
        "cascades_order_3": [asdict(c) for c in forensics.cascades_order_3],
        "do_calculus_matrix": forensics.do_calculus_matrix,
    }

    return CoSynthesisResponse(
        status="SUCCESS",
        original_query=raw_query,
        detected_gaps=gaps if gaps else ["Dotaz vykazuje vysokou jasnost a kompletnost."],
        cascade_preview=cascade_preview,
        completion_proposals=proposals,
    )


@engine_router.post("/analyze-latent-causality", response_model=LatentCausalState)
async def analyze_latent_causality(
    req: CoSynthesisRequest,
    current_user: User = Depends(get_current_user),
    db: AsyncSession = Depends(get_db),
) -> LatentCausalState:
    """
    Vykoná asynchronní analýzu skrytých kauzálních vazeb, Bettiho čísel, perkolace p_c a vytvoří PoN ledovec.
    """
    await set_pg_rls_context(db, str(current_user.id), current_user.role)
    return await LatentCausalEngine.analyze_query_causality_async(req.query, db=db)
