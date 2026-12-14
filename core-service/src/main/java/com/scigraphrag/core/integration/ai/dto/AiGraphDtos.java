package com.scigraphrag.core.integration.ai.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.UUID;

public final class AiGraphDtos {
    private AiGraphDtos() {}

    public record Envelope(int code, String message, JsonNode data) {}

    public record GraphQueryRequest(
            UUID correlationId,
            UUID projectId,
            UUID requestedByUserId,
            UUID requestedByMemberId,
            UUID buildId,
            String queryType,
            String text,
            java.util.List<UUID> entityIds,
            java.util.List<String> entityTypes,
            java.util.List<String> relationTypes,
            Integer maxDepth,
            Integer maxNodes,
            Integer offset) {}

    public record EvidenceRequest(
            UUID correlationId,
            UUID projectId,
            UUID requestedByUserId,
            UUID requestedByMemberId,
            UUID buildId,
            String targetType,
            UUID targetId) {}

    public record QaRequest(
            UUID correlationId,
            UUID resultId,
            String idempotencyKey,
            UUID projectId,
            UUID requestedByUserId,
            UUID requestedByMemberId,
            UUID buildId,
            String question,
            String retrievalPreference,
            Integer maxEvidenceItems,
            java.util.List<java.util.Map<String, Object>> conversationEvidence,
            String mode,
            java.util.Map<String, Object> projectContext) {}

    public record HiddenPathRequest(
            UUID correlationId,
            UUID resultId,
            String idempotencyKey,
            UUID projectId,
            UUID requestedByUserId,
            UUID requestedByMemberId,
            UUID buildId,
            UUID sourceEntityId,
            UUID targetEntityId,
            Integer maxHops,
            String cursor,
            Integer maxPaths) {}

    public record HiddenPathOverviewRequest(
            UUID correlationId,
            UUID resultId,
            String idempotencyKey,
            UUID projectId,
            UUID requestedByUserId,
            UUID requestedByMemberId,
            UUID buildId,
            Integer maxHops,
            String cursor,
            Integer maxPaths) {}

    public record AssertionSearchRequest(
            UUID correlationId,
            UUID projectId,
            UUID requestedByUserId,
            UUID requestedByMemberId,
            UUID buildId,
            String status,
            String query,
            int page,
            int size) {}

    public record CurationRequest(
            UUID correlationId,
            UUID actionId,
            String idempotencyKey,
            UUID projectId,
            UUID requestedByUserId,
            UUID requestedByMemberId,
            UUID buildId,
            String actionType,
            UUID targetId,
            UUID mergeTargetEntityId,
            String reason) {}

    public record FindingValidityRequest(
            UUID correlationId,
            UUID findingId,
            UUID projectId,
            UUID buildId,
            String snapshotHash,
            java.util.List<UUID> assertionIds,
            java.util.List<UUID> evidenceUnitIds) {}

    public record FindingValidityResult(
            UUID findingId, String currentValidity, Instant checkedAt, String checkError) {}
}
