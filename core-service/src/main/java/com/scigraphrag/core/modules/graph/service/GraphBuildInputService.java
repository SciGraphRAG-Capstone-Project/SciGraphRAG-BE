package com.scigraphrag.core.modules.graph.service;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.entity.PaperEntity;
import com.scigraphrag.core.modules.paper.entity.PaperSourceEntity;
import com.scigraphrag.core.modules.paper.entity.ProjectPaperEntity;
import com.scigraphrag.core.modules.paper.repository.PaperLibraryRepository;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Resolves the exact current Library occurrences before a build may be created. */
@Service
@RequiredArgsConstructor
public class GraphBuildInputService {
    private final ProjectService projects;
    private final IdentityDirectoryService identities;
    private final PaperLibraryRepository papers;
    private final GraphProcessingInputRepository processing;

    @Transactional(readOnly = true)
    public ProjectService.ProjectView authorize(UUID actorId, UUID projectId) {
        if (!identities.isActive(actorId)) {
            throw error(
                    HttpStatus.FORBIDDEN, ErrorCode.PERMISSION_DENIED, "Active account required");
        }
        var project = projects.getProject(actorId, projectId);
        var member = project.currentMembership();
        if (member == null
                || member.role() != ProjectRole.OWNER
                || !member.effectivePermissions().contains("GRAPH_BUILD_INITIATE")) {
            throw error(
                    HttpStatus.FORBIDDEN, ErrorCode.PERMISSION_DENIED, "Project OWNER required");
        }
        if (project.status() != ProjectStatus.ACTIVE) {
            throw error(
                    HttpStatus.CONFLICT,
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Project must be ACTIVE");
        }
        return project;
    }

    @Transactional(readOnly = true)
    public List<SourceInput> prepare(UUID actorId, UUID projectId, List<UUID> paperIds) {
        authorize(actorId, projectId);
        if (paperIds == null
                || paperIds.isEmpty()
                || paperIds.stream().anyMatch(java.util.Objects::isNull)
                || new HashSet<>(paperIds).size() != paperIds.size()) {
            throw error(
                    HttpStatus.BAD_REQUEST,
                    ErrorCode.VALIDATION_ERROR,
                    "Distinct Paper IDs required");
        }
        var selected = new ArrayList<SourceInput>();
        for (UUID paperId : paperIds.stream().sorted().toList()) {
            Object[] row = papers.find(projectId, paperId);
            if (row == null) {
                throw error(
                        HttpStatus.CONFLICT, ErrorCode.PAPER_NOT_INCLUDED, "Paper is not linked");
            }
            var occurrence = (ProjectPaperEntity) row[0];
            var paper = (PaperEntity) row[1];
            var source = (PaperSourceEntity) row[2];
            if (!occurrence.isLinked()
                    || !("READY".equals(occurrence.getStatus())
                            || "PARTIAL".equals(occurrence.getStatus()))
                    || !projectId.equals(occurrence.getProjectId())
                    || !projectId.equals(paper.getProjectId())
                    || !projectId.equals(source.getProjectId())
                    || !paperId.equals(occurrence.getPaperId())
                    || !paperId.equals(source.getPaperId())
                    || !source.getId().equals(occurrence.getSourceId())
                    || !paper.getContentSha256().equals(source.getSha256())) {
                throw error(
                        HttpStatus.CONFLICT,
                        ErrorCode.PAPER_NOT_READY,
                        "Paper source is not build ready");
            }
            var processed =
                    processing.latest(projectId, paperId, source.getId(), source.getSha256());
            if (processed == null) {
                throw error(
                        HttpStatus.CONFLICT,
                        ErrorCode.PAPER_NOT_READY,
                        "Paper processing artifact is not build ready");
            }
            selected.add(
                    new SourceInput(
                            occurrence.getId(),
                            paperId,
                            source.getId(),
                            source.getIngestionRunId(),
                            source.getFinalObjectKey(),
                            source.getSha256(),
                            processed));
        }
        return List.copyOf(selected);
    }

    public record SourceInput(
            UUID projectPaperId,
            UUID paperId,
            UUID sourceId,
            UUID ingestionRunId,
            String objectKey,
            String sha256,
            GraphProcessingInputRepository.ProcessingInput processing) {}

    private static ApiException error(HttpStatus status, ErrorCode code, String message) {
        return new ApiException(status, code, message);
    }
}
