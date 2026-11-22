package com.scigraphrag.core.modules.paper.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.papersource.PaperSourceTransientException;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.service.PaperSearchService;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort.PaperSearchCandidate;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort.PaperSearchQuery;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PaperSearchServiceImpl implements PaperSearchService {
    private final IdentityDirectoryService identities;
    private final ProjectService projects;
    private final PaperSourcePort source;

    @Override
    public List<PaperSearchCandidate> search(
            UUID actorUserId, UUID projectId, PaperSearchQuery query) {
        if (!identities.isActive(actorUserId))
            throw new ApiException(
                    HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, "Active account required");
        var project = projects.getProject(actorUserId, projectId);
        if (project.status() != ProjectStatus.ACTIVE
                || project.currentMembership() == null
                || !project.currentMembership()
                        .effectivePermissions()
                        .contains(ProjectPermissionCode.PAPER_SEARCH.code())) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    ErrorCode.PERMISSION_DENIED,
                    "PAPER_SEARCH access required on ACTIVE Project");
        }
        try {
            return source.search(query);
        } catch (PaperSourceTransientException unavailable) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    ErrorCode.SOURCE_RETRIEVAL_FAILED,
                    "Paper source temporarily unavailable");
        }
    }
}
