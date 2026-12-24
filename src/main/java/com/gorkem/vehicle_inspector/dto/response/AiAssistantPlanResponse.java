package com.gorkem.vehicle_inspector.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record AiAssistantPlanResponse(
        String intent,
        @JsonProperty("in_scope") boolean inScope,
        @JsonProperty("use_rag") boolean useRag,
        @JsonProperty("knowledge_source") String knowledgeSource,
        @JsonProperty("tool_name") String toolName,
        String reason,
        @JsonProperty("automotive_relevance") double automotiveRelevance,
        @JsonProperty("assistant_capability") double assistantCapability,
        @JsonProperty("evidence_score") double evidenceScore,
        @JsonProperty("evidence_sufficient") boolean evidenceSufficient,
        @JsonProperty("clarification_needed") boolean clarificationNeeded,
        @JsonProperty("clarification_message") String clarificationMessage,
        List<AiAssistantRetrievedContext> context,
        @JsonProperty("public_query") String publicQuery) {

    public record AiAssistantRetrievedContext(
            String title, String category, String content, double similarity,
            @JsonProperty("source_name") String sourceName,
            @JsonProperty("source_url") String sourceUrl) {}
}
