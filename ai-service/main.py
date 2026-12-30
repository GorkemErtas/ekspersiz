import logging
import os
from threading import Lock

from fastapi import FastAPI, HTTPException

from app.service_security import ServiceSecurityMiddleware
from app.damage_analysis.api import router as vision_router, runtime as vision_runtime
from app.assistant.api_schemas import AssistantPlanRequest, AssistantPlanResponse, RetrievedContext
from app.assistant.domain_classifier import SemanticDomainClassifier
from app.assistant.embeddings import LocalMultilingualEmbedder
from app.assistant.vector_store import PgVectorKnowledgeStore
from app.assistant.retriever import SemanticRetriever
from app.assistant.settings import AssistantSettings


logger = logging.getLogger(__name__)


app = FastAPI(
    title="EksperSiz AI API",
    version="1.4.0",
    docs_url=None,
    redoc_url=None,
    openapi_url=None,
)
app.add_middleware(ServiceSecurityMiddleware)


@app.get("/health")
def health_check():
    return {
        "status": "UP",
        "service": "vehicle-damage-ai",
        "version": app.version,
        "damageAnalysis": vision_runtime.status(),
    }


app.include_router(vision_router)


assistant_router = SemanticDomainClassifier()
_assistant_retriever = None
_assistant_retriever_lock = Lock()


def get_assistant_retriever():
    global _assistant_retriever
    if _assistant_retriever is None:
        with _assistant_retriever_lock:
            if _assistant_retriever is None:
                database_url = os.getenv("DATABASE_URL")
                if not database_url:
                    raise RuntimeError("DATABASE_URL is required for assistant RAG retrieval")
                _assistant_retriever = SemanticRetriever(
                    LocalMultilingualEmbedder(),
                    PgVectorKnowledgeStore(database_url),
                    AssistantSettings.from_env(),
                )
    return _assistant_retriever


@app.get("/ready")
def deployment_readiness():
    # Railway also polls this route on running replicas. Keep it local and cheap:
    # no database traffic, model allocation, or paid provider calls. The container
    # startup preflight verifies the actual database and local model separately.
    if os.getenv("ASSISTANT_EMBEDDING_LOCAL_ONLY", "false").lower() != "true":
        raise HTTPException(status_code=503, detail="Not ready")
    if not os.getenv("DATABASE_URL"):
        raise HTTPException(status_code=503, detail="Not ready")
    if os.getenv("DAMAGE_ANALYSIS_ENABLED", "true").lower() == "true" and vision_runtime.status() != "READY":
        raise HTTPException(status_code=503, detail="Not ready")
    try:
        AssistantSettings.from_env()
    except (ValueError, TypeError):
        raise HTTPException(status_code=503, detail="Not ready")
    return {"status": "READY"}


@app.get("/api/v1/assistant/readiness")
def assistant_readiness():
    try:
        database_url = os.getenv("DATABASE_URL")
        if not database_url:
            raise RuntimeError("DATABASE_URL is not configured")
        store = PgVectorKnowledgeStore(database_url)
        storage = store.readiness()
        ready = (
            bool(storage["pgvector"])
            and int(storage["active_documents"]) > 0
            and int(storage["active_chunks"]) > 0
            and int(storage["embedding_dimensions"]) == 384
        )
        return {"status": "READY" if ready else "NOT_READY", **storage}
    except Exception:
        logger.exception("Assistant readiness check failed.")
        raise HTTPException(status_code=503, detail="Assistant RAG is not ready.")


@app.post("/api/v1/assistant/plan", response_model=AssistantPlanResponse)
def plan_assistant_turn(request: AssistantPlanRequest) -> AssistantPlanResponse:
    context_lines = []
    for item in request.history:
        context_lines.append(f"{item.role.upper()}: {item.content}")
    if request.vehicle_context is not None:
        vehicle = request.vehicle_context
        context_lines.append(
            f"SELECTED_VEHICLE: {vehicle.brand} {vehicle.model}, model year {vehicle.modelYear}"
        )
    conversation_context = "\n".join(context_lines)
    decision = assistant_router.route(
        request.question, conversation_context=conversation_context
    )
    context = []
    evidence_score = 0.0
    evidence_sufficient = True
    clarification_needed = decision.clarification_needed
    clarification_message = decision.clarification_message

    if decision.in_scope and decision.intent.value == "VEHICLE_SPEC" and decision.knowledge_source == "PUBLIC_WEB":
        has_selected_vehicle = request.vehicle_context is not None
        missing = []
        if not has_selected_vehicle:
            if decision.vehicle_year is None:
                missing.append("model yılı")
            if not decision.vehicle_make:
                missing.append("marka")
            if not decision.vehicle_model:
                missing.append("model")
        if missing:
            clarification_needed = True
            clarification_message = (
                "Bunu doğru yanıtlayabilmem için " + ", ".join(missing)
                + " bilgisini de paylaşır mısınız?"
            )

    if decision.in_scope and decision.use_rag and not clarification_needed:
        retriever = get_assistant_retriever()
        chunks = retriever.retrieve(decision.standalone_query or request.question)
        context = [RetrievedContext(title=x.title, category=x.category, content=x.content, similarity=x.similarity, source_name=x.source_name, source_url=x.source_url) for x in chunks]
        evidence_score = max((x.similarity for x in chunks), default=0.0)
        evidence_sufficient = evidence_score >= retriever.settings.evidence_min_similarity
    return AssistantPlanResponse(
        intent=decision.intent.value,
        in_scope=decision.in_scope,
        use_rag=decision.use_rag,
        knowledge_source=decision.knowledge_source,
        public_query=decision.standalone_query if decision.knowledge_source == "PUBLIC_WEB" else None,
        tool_name=decision.tool_name,
        reason=decision.reason,
        automotive_relevance=decision.automotive_relevance,
        assistant_capability=decision.assistant_capability,
        evidence_score=evidence_score,
        evidence_sufficient=evidence_sufficient,
        clarification_needed=clarification_needed,
        clarification_message=clarification_message,
        context=context,
    )
