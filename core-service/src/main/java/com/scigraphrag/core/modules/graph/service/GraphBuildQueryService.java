package com.scigraphrag.core.modules.graph.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.graph.service.impl.GraphBuildQueryJpaRepository;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.entity.PaperEntity;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class GraphBuildQueryService {
    private final GraphBuildQueryJpaRepository repository;
    private final ProjectService projects;
    private final IdentityDirectoryService identities;
    private final ObjectMapper mapper;

    @Transactional(readOnly = true)
    public Page list(UUID actorId, UUID projectId, int page, int size) {
        authorize(actorId, projectId);
        long total = repository.count(projectId);
        int pages = (int) ((total + size - 1) / size);
        return new Page(
                repository.list(projectId, page, size).stream().map(this::map).toList(),
                new PageMetadata(page, size, total, pages, page == 0, page >= pages - 1));
    }

    @Transactional(readOnly = true)
    public Build get(UUID actorId, UUID projectId, UUID buildId) {
        authorize(actorId, projectId);
        Object[] row = repository.find(projectId, buildId);
        Build build = require(row);
        var history =
                repository.stageHistory(projectId, buildId).stream()
                        .map(
                                item -> {
                                    Object[] stage = (Object[]) item;
                                    return new Stage((String) stage[0], toInstant(stage[1]));
                                })
                        .toList();
        return new Build(
                build.id(),
                build.projectId(),
                build.paperIds(),
                build.jobId(),
                build.buildNumber(),
                build.graphSchemaVersion(),
                build.pipelineConfigId(),
                build.status(),
                build.qualitySummary(),
                build.active(),
                build.activatedAt(),
                build.createdAt(),
                build.completedAt(),
                history,
                paperDetails(projectId, row[row.length - 1]));
    }

    @Transactional(readOnly = true)
    public Build active(UUID actorId, UUID projectId) {
        authorize(actorId, projectId);
        return require(repository.active(projectId));
    }

    private void authorize(UUID actorId, UUID projectId) {
        if (!identities.isActive(actorId)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, ErrorCode.PERMISSION_DENIED, "Active account required");
        }
        var project = projects.getProject(actorId, projectId);
        var member = project.currentMembership();
        if ((project.status() != ProjectStatus.ACTIVE && project.status() != ProjectStatus.ARCHIVED)
                || member == null
                || !member.effectivePermissions().contains("PROJECT_VIEW")
                || !member.effectivePermissions().contains("GRAPH_VIEW")) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, ErrorCode.PERMISSION_DENIED, "Graph build access denied");
        }
    }

    private Build require(Object[] row) {
        if (row == null) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "Graph build was not found");
        }
        return map(row);
    }

    private Build map(Object[] row) {
        try {
            int manifestIndex = row.length - 1;
            JsonNode paperManifest = mapper.readTree(row[manifestIndex].toString());
            if (!paperManifest.isArray() || paperManifest.isEmpty())
                throw new IllegalStateException();
            var paperIds = new ArrayList<UUID>();
            for (JsonNode item : paperManifest) {
                paperIds.add(UUID.fromString(item.required("paperId").asText()));
            }
            Map<String, Object> quality =
                    row[7] == null
                            ? null
                            : mapper.convertValue(
                                    mapper.readTree(row[7].toString()),
                                    new com.fasterxml.jackson.core.type.TypeReference<
                                            Map<String, Object>>() {});
            return new Build(
                    (UUID) row[0],
                    (UUID) row[1],
                    List.copyOf(paperIds),
                    (UUID) row[2],
                    ((Number) row[3]).intValue(),
                    (String) row[4],
                    (String) row[5],
                    "ACTIVE".equals(row[6]) && !((Boolean) row[8]) ? "SUPERSEDED" : (String) row[6],
                    quality,
                    (Boolean) row[8],
                    row[9] == null ? null : toInstant(row[9]),
                    toInstant(row[10]),
                    row.length > 12 && row[11] != null ? toInstant(row[11]) : null,
                    List.of(),
                    null);
        } catch (Exception ex) {
            throw new ApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    ErrorCode.INTERNAL_ERROR,
                    "Graph build metadata is invalid");
        }
    }

    private List<BuildPaper> paperDetails(UUID projectId, Object manifestJson) {
        try {
            JsonNode manifest = mapper.readTree(manifestJson.toString());
            if (!manifest.isArray() || manifest.isEmpty()) throw new IllegalStateException();
            var result = new ArrayList<BuildPaper>();
            for (JsonNode item : manifest) {
                UUID paperId = UUID.fromString(item.required("paperId").asText());
                PaperEntity paper = repository.paper(projectId, paperId);
                if (paper != null
                        && (!projectId.equals(paper.getProjectId())
                                || !paperId.equals(paper.getId()))) {
                    throw new IllegalStateException("Paper metadata is outside build scope");
                }
                JsonNode processing = item.path("processing");
                result.add(
                        new BuildPaper(
                                paperId,
                                paper == null ? null : paper.getCanonicalTitle(),
                                paper == null ? null : paper.getAuthors(),
                                paper == null ? null : paper.getPublicationYear(),
                                paper == null ? null : paper.getVenue(),
                                paper == null ? null : paper.getNormalizedDoi(),
                                paper == null ? null : paper.getNormalizedArxivId(),
                                uuidOrNull(item.path("sourceId")),
                                textOrNull(item.path("sha256")),
                                uuidOrNull(processing.path("runId")),
                                textOrNull(processing.path("configId"))));
            }
            return List.copyOf(result);
        } catch (Exception ex) {
            throw new ApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    ErrorCode.INTERNAL_ERROR,
                    "Graph build Paper metadata is invalid");
        }
    }

    private static UUID uuidOrNull(JsonNode node) {
        return node.isTextual() ? UUID.fromString(node.asText()) : null;
    }

    private static String textOrNull(JsonNode node) {
        return node.isTextual() && !node.asText().isBlank() ? node.asText() : null;
    }

    private static Instant toInstant(Object value) {
        return value instanceof Instant instant ? instant : ((OffsetDateTime) value).toInstant();
    }

    public record Stage(String status, Instant enteredAt) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record BuildPaper(
            UUID paperId,
            String title,
            List<String> authors,
            Integer publicationYear,
            String venue,
            String doi,
            String arxivId,
            UUID sourceId,
            String sourceSha256,
            UUID processingRunId,
            String processingConfigId) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Build(
            UUID id,
            UUID projectId,
            List<UUID> paperIds,
            UUID jobId,
            int buildNumber,
            String graphSchemaVersion,
            String pipelineConfigId,
            String status,
            Map<String, Object> qualitySummary,
            boolean active,
            Instant activatedAt,
            Instant createdAt,
            Instant completedAt,
            List<Stage> stageHistory,
            List<BuildPaper> papers) {
        public Build(
                UUID id,
                UUID projectId,
                List<UUID> paperIds,
                UUID jobId,
                int buildNumber,
                String graphSchemaVersion,
                String pipelineConfigId,
                String status,
                Map<String, Object> qualitySummary,
                boolean active,
                Instant activatedAt,
                Instant createdAt,
                Instant completedAt) {
            this(
                    id,
                    projectId,
                    paperIds,
                    jobId,
                    buildNumber,
                    graphSchemaVersion,
                    pipelineConfigId,
                    status,
                    qualitySummary,
                    active,
                    activatedAt,
                    createdAt,
                    completedAt,
                    List.of(),
                    null);
        }
    }

    public record PageMetadata(
            int page, int size, long totalElements, int totalPages, boolean first, boolean last) {}

    public record Page(List<Build> items, PageMetadata page) {}
}
