from dataclasses import dataclass
from enum import Enum


class AssistantIntent(str, Enum):
    VEHICLE_GENERAL = "VEHICLE_GENERAL"
    INSPECTION = "INSPECTION"
    MAINTENANCE = "MAINTENANCE"
    DRIVING_USAGE = "DRIVING_USAGE"
    SAFETY = "SAFETY"
    VEHICLE_SPEC = "VEHICLE_SPEC"
    USER_VEHICLE = "USER_VEHICLE"
    DAMAGE_HISTORY = "DAMAGE_HISTORY"
    REMINDER = "REMINDER"
    APP_HELP = "APP_HELP"
    OUT_OF_SCOPE = "OUT_OF_SCOPE"


@dataclass(frozen=True)
class RouteDecision:
    intent: AssistantIntent
    in_scope: bool
    use_rag: bool = False
    knowledge_source: str = "PUBLIC_WEB"
    tool_name: str | None = None
    reason: str = ""
    automotive_relevance: float = 0.0
    assistant_capability: float = 0.0
    vehicle_year: int | None = None
    vehicle_make: str | None = None
    vehicle_model: str | None = None
    clarification_needed: bool = False
    clarification_message: str | None = None
    standalone_query: str | None = None
