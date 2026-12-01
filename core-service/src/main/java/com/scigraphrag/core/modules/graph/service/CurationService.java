package com.scigraphrag.core.modules.graph.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.ai.client.AiGraphClient;
import com.scigraphrag.core.integration.ai.dto.AiGraphDtos.CurationRequest;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.graph.dto.request.CurationActionRequest;
import com.scigraphrag.core.modules.graph.dto.request.CurationDecisionRequest;
import com.scigraphrag.core.modules.graph.service.impl.CurationActionJpaRepository;
import com.scigraphrag.core.modules.graph.service.impl.CurationActionJpaRepository.RequestRecord;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class CurationService {
    private final GraphAccessService access;
    private final CurationActionJpaRepository repository;
    private final AiGraphClient client;
    private final ObjectMapper mapper;
    private final Clock clock;

    public Result apply(
            UUID actorId,
            UUID projectId,
            UUID correlationId,
            String idempotencyKey,
            CurationActionRequest request) {
        var scope =
                access.require(
                        actorId, projectId, ProjectPermissionCode.GRAPH_CURATION_REQUEST, true);
        boolean merge =
                request.actionType() == CurationActionRequest.ActionType.MERGE_EXISTING_ENTITIES;
        if (merge != (request.mergeTargetEntityId() != null)
                || request.targetId().equals(request.mergeTargetEntityId())) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Merge target is required only for distinct entity merge");
        }
        Map<String, Object> input = new TreeMap<>();
        input.put("buildId", scope.buildId());
        input.put("actionType", request.actionType());
        input.put("targetId", request.targetId());
        input.put("mergeTargetEntityId", request.mergeTargetEntityId());
        input.put("reason", request.reason().trim());
        input.put("context", request.context());
        String hash = hash(input);
        if (scope.role() == ProjectRole.CURATOR || scope.role() == ProjectRole.RESEARCHER) {
            String approvalStatus =
                    scope.role() == ProjectRole.RESEARCHER ? "PENDING_CURATOR" : "PENDING_OWNER";
            var action =
                    repository.reserveRequest(
                            UUID.randomUUID(),
                            projectId,
                            scope.buildId(),
                            scope.memberId(),
                            request.actionType().name(),
                            request.targetId(),
                            request.mergeTargetEntityId(),
                            request.reason().trim(),
                            json(request.context()),
                            scope.role().name(),
                            approvalStatus,
                            idempotencyKey,
                            hash,
                            correlationId,
                            clock.instant());
            if (!action.requestHash().equals(hash)) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        ErrorCode.IDEMPOTENCY_CONFLICT,
                        "Idempotency key was already used for a different curation request");
            }
            return new Result(
                    action.id(),
                    scope.role() == ProjectRole.RESEARCHER
                            ? "PENDING_CURATOR_REVIEW"
                            : "PENDING_OWNER_APPROVAL");
        }
        if (scope.role() != ProjectRole.OWNER) throw deniedCurationRequest();
        var reservation =
                repository.reserve(
                        UUID.randomUUID(),
                        projectId,
                        scope.buildId(),
                        scope.memberId(),
                        request.actionType().name(),
                        request.targetId(),
                        request.mergeTargetEntityId(),
                        request.reason().trim(),
                        idempotencyKey,
                        hash,
                        correlationId,
                        clock.instant());
        var action = reservation.action();
        if (!action.requestHash().equals(hash)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.IDEMPOTENCY_CONFLICT,
                    "Idempotency key was already used for a different curation action");
        }
        if ("APPLIED".equals(action.status())) return new Result(action.id(), action.status());
        if (!reservation.executeProvider()) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.IDEMPOTENCY_CONFLICT,
                    "Curation action with this key is still being applied");
        }
        try {
            JsonNode data =
                    GraphDiscoveryService.requireData(
                            client.curate(
                                    new CurationRequest(
                                            correlationId,
                                            action.id(),
                                            idempotencyKey,
                                            projectId,
                                            actorId,
                                            scope.memberId(),
                                            scope.buildId(),
                                            request.actionType().name(),
                                            request.targetId(),
                                            request.mergeTargetEntityId(),
                                            request.reason().trim())));
            String status = data.path("status").asText();
            if (!action.id().toString().equals(data.path("actionId").asText())
                    || !("APPLIED".equals(status)
                            || "FAILED_VALIDATION".equals(status)
                            || "FAILED_APPLICATION".equals(status))) {
                throw new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        ErrorCode.AI_SERVICE_UNAVAILABLE,
                        "AI curation result is incompatible with its action");
            }
            repository.finish(action.id(), status, clock.instant());
            return new Result(action.id(), status);
        } catch (RuntimeException failure) {
            repository.finish(action.id(), "FAILED_APPLICATION", clock.instant());
            if (failure instanceof ApiException api) throw api;
            throw AiGraphCallSupport.map(failure);
        }
    }

    public RequestPage list(UUID actorId, UUID projectId, String status, int page, int size) {
        var scope = reviewer(actorId, projectId);
        String normalized = normalizeRequestStatus(status, scope.role());
        if (scope.role() == ProjectRole.CURATOR && "PENDING".equalsIgnoreCase(status)) {
            normalized = "PENDING_CURATOR";
        }
        var result =
                repository.listForReviewer(
                        scope.projectId(), scope.role().name(), normalized, page, size);
        int totalPages = (int) Math.ceil((double) result.total() / size);
        return new RequestPage(
                result.items().stream().map(this::view).toList(),
                new Page(
                        page, size, result.total(), totalPages, page == 0, page + 1 >= totalPages));
    }

    public RequestView get(UUID actorId, UUID projectId, UUID requestId) {
        var scope = reviewer(actorId, projectId);
        RequestRecord request = repository.find(projectId, requestId);
        if (request == null || !canReview(scope.role(), request)) throw notFound();
        return view(request);
    }

    public RequestPage listMine(UUID actorId, UUID projectId, String status, int page, int size) {
        var scope =
                access.require(
                        actorId, projectId, ProjectPermissionCode.GRAPH_CURATION_REQUEST, false);
        String normalized = normalizeRequestStatus(status, scope.role());
        var result =
                repository.listByRequester(
                        scope.projectId(), scope.memberId(), normalized, page, size);
        return page(result, page, size);
    }

    public RequestView getMine(UUID actorId, UUID projectId, UUID requestId) {
        var scope =
                access.require(
                        actorId, projectId, ProjectPermissionCode.GRAPH_CURATION_REQUEST, false);
        RequestRecord request =
                repository.findByRequester(scope.projectId(), requestId, scope.memberId());
        if (request == null) throw notFound();
        return view(request);
    }

    public Result decide(
            UUID actorId,
            UUID projectId,
            UUID requestId,
            UUID correlationId,
            String idempotencyKey,
            CurationDecisionRequest decision) {
        var scope = reviewer(actorId, projectId);
        RequestRecord existing = repository.find(projectId, requestId);
        if (existing == null || !canReview(scope.role(), existing)) throw notFound();
        String expectedPending =
                scope.role() == ProjectRole.CURATOR ? "PENDING_CURATOR" : "PENDING_OWNER";
        if (expectedPending.equals(existing.approvalStatus())
                && !scope.buildId().equals(existing.buildId())) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "This request belongs to an older graph build and can no longer be applied");
        }
        Map<String, Object> decisionInput = new TreeMap<>();
        decisionInput.put("requestId", requestId);
        decisionInput.put("decision", decision.decision());
        decisionInput.put("reason", trimToNull(decision.reason()));
        String decisionHash = hash(decisionInput);
        var reservation =
                scope.role() == ProjectRole.CURATOR
                        ? repository.decideAsCurator(
                                projectId,
                                requestId,
                                scope.memberId(),
                                decision.decision().name(),
                                trimToNull(decision.reason()),
                                idempotencyKey,
                                decisionHash,
                                clock.instant())
                        : repository.decide(
                                projectId,
                                requestId,
                                scope.memberId(),
                                decision.decision().name(),
                                trimToNull(decision.reason()),
                                idempotencyKey,
                                decisionHash,
                                clock.instant());
        if (reservation.request() == null) throw notFound();
        if (reservation.replay()) {
            return new Result(
                    requestId,
                    "REJECTED".equals(reservation.request().approvalStatus())
                            ? "REJECTED"
                            : resultStatus(scope.role(), reservation.request()));
        }
        if (!reservation.executeProvider()) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "This curation request has already been reviewed");
        }
        if (decision.decision() == CurationDecisionRequest.Decision.REJECT) {
            return new Result(requestId, "REJECTED");
        }
        if (scope.role() == ProjectRole.CURATOR) {
            return new Result(requestId, "PENDING_OWNER_APPROVAL");
        }
        RequestRecord request = reservation.request();
        try {
            JsonNode data =
                    GraphDiscoveryService.requireData(
                            client.curate(
                                    new CurationRequest(
                                            correlationId,
                                            request.id(),
                                            idempotencyKey,
                                            projectId,
                                            actorId,
                                            scope.memberId(),
                                            request.buildId(),
                                            request.actionType(),
                                            request.targetId(),
                                            request.mergeTargetEntityId(),
                                            request.reason())));
            String providerStatus = data.path("status").asText();
            if (!request.id().toString().equals(data.path("actionId").asText())
                    || !("APPLIED".equals(providerStatus)
                            || "FAILED_VALIDATION".equals(providerStatus)
                            || "FAILED_APPLICATION".equals(providerStatus))) {
                throw new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        ErrorCode.AI_SERVICE_UNAVAILABLE,
                        "AI curation result is incompatible with its approved request");
            }
            repository.finish(request.id(), providerStatus, clock.instant());
            return new Result(request.id(), providerStatus);
        } catch (RuntimeException failure) {
            repository.finish(request.id(), "FAILED_APPLICATION", clock.instant());
            if (failure instanceof ApiException api) throw api;
            throw AiGraphCallSupport.map(failure);
        }
    }

    private String hash(Object value) {
        try {
            byte[] bytes = mapper.writeValueAsBytes(value);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (JsonProcessingException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Curation action could not be hashed", failure);
        }
    }

    private GraphAccessService.Access reviewer(UUID actorId, UUID projectId) {
        var scope = access.require(actorId, projectId, ProjectPermissionCode.GRAPH_CURATE, true);
        if (scope.role() != ProjectRole.OWNER && scope.role() != ProjectRole.CURATOR) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    ErrorCode.PERMISSION_DENIED,
                    "Only a Project Curator or Owner can review curation requests");
        }
        return scope;
    }

    private String normalizeRequestStatus(String status, ProjectRole role) {
        String normalized =
                status == null || status.isBlank() || "ALL".equalsIgnoreCase(status)
                        ? null
                        : status.toUpperCase();
        if ("PENDING".equals(normalized)) {
            normalized = role == ProjectRole.RESEARCHER ? "PENDING_CURATOR" : "PENDING_OWNER";
        }
        if (normalized != null
                && !List.of("PENDING_CURATOR", "PENDING_OWNER", "APPROVED", "REJECTED")
                        .contains(normalized)) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Unsupported curation request status");
        }
        return normalized;
    }

    private RequestPage page(CurationActionJpaRepository.RequestPage result, int page, int size) {
        int totalPages = (int) Math.ceil((double) result.total() / size);
        return new RequestPage(
                result.items().stream().map(this::view).toList(),
                new Page(
                        page, size, result.total(), totalPages, page == 0, page + 1 >= totalPages));
    }

    private RequestView view(RequestRecord value) {
        try {
            return new RequestView(
                    value.id(),
                    value.buildId(),
                    value.requesterMemberId(),
                    value.requesterName(),
                    value.requesterEmail(),
                    value.requesterRole(),
                    value.actionType(),
                    value.targetId(),
                    value.mergeTargetEntityId(),
                    value.reason(),
                    mapper.readTree(value.detailJson()),
                    value.approvalStatus(),
                    value.applicationStatus(),
                    value.createdAt(),
                    value.curatorReviewerMemberId(),
                    value.curatorReviewerName(),
                    value.curatorReviewedAt(),
                    value.curatorReviewReason(),
                    value.reviewerMemberId(),
                    value.reviewerName(),
                    value.reviewedAt(),
                    value.reviewReason());
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Curation request details are invalid", failure);
        }
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException(
                    "Curation request details could not be recorded", failure);
        }
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean canReview(ProjectRole role, RequestRecord request) {
        return role == ProjectRole.OWNER
                ? "CURATOR".equals(request.requesterRole())
                        || (request.curatorReviewerMemberId() != null
                                && (!"REJECTED".equals(request.approvalStatus())
                                        || request.reviewerMemberId() != null))
                : "RESEARCHER".equals(request.requesterRole());
    }

    private static String resultStatus(ProjectRole role, RequestRecord request) {
        if (role == ProjectRole.CURATOR && "PENDING_OWNER".equals(request.approvalStatus())) {
            return "PENDING_OWNER_APPROVAL";
        }
        return request.applicationStatus();
    }

    private static ApiException deniedCurationRequest() {
        return new ApiException(
                HttpStatus.FORBIDDEN,
                ErrorCode.PERMISSION_DENIED,
                "This Project role cannot submit graph correction requests");
    }

    private static ApiException notFound() {
        return new ApiException(
                HttpStatus.NOT_FOUND,
                ErrorCode.RESOURCE_NOT_FOUND,
                "Curation request was not found");
    }

    public record Result(UUID actionId, String status) {}

    public record RequestView(
            UUID requestId,
            UUID buildId,
            UUID requestedByMemberId,
            String requestedByName,
            String requestedByEmail,
            String requestedByRole,
            String actionType,
            UUID targetId,
            UUID mergeTargetEntityId,
            String reason,
            JsonNode context,
            String approvalStatus,
            String applicationStatus,
            java.time.Instant createdAt,
            UUID curatorReviewedByMemberId,
            String curatorReviewedByName,
            java.time.Instant curatorReviewedAt,
            String curatorReviewReason,
            UUID reviewedByMemberId,
            String reviewedByName,
            java.time.Instant reviewedAt,
            String reviewReason) {}

    public record Page(
            int page, int size, long totalElements, int totalPages, boolean first, boolean last) {}

    public record RequestPage(java.util.List<RequestView> items, Page page) {}
}
