package com.scigraphrag.core.modules.graph.service;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.graph.service.impl.GraphBuildQueryJpaRepository;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class GraphAccessService {
    private final IdentityDirectoryService identities;
    private final ProjectService projects;
    private final GraphBuildQueryJpaRepository builds;

    @Transactional(readOnly = true)
    public Access require(
            UUID actorId, UUID projectId, ProjectPermissionCode permission, boolean mutation) {
        return requireBuild(actorId, projectId, permission, mutation, null).access();
    }

    @Transactional(readOnly = true)
    public ReadAccess requireReadBuild(
            UUID actorId, UUID projectId, ProjectPermissionCode permission, UUID requestedBuildId) {
        return requireBuild(actorId, projectId, permission, false, requestedBuildId);
    }

    private ReadAccess requireBuild(
            UUID actorId,
            UUID projectId,
            ProjectPermissionCode permission,
            boolean mutation,
            UUID requestedBuildId) {
        if (!identities.isActive(actorId)) throw denied();
        var project = projects.getProject(actorId, projectId);
        var member = project.currentMembership();
        boolean validState =
                mutation
                        ? project.status() == ProjectStatus.ACTIVE
                        : project.status() == ProjectStatus.ACTIVE
                                || project.status() == ProjectStatus.ARCHIVED;
        if (!validState
                || member == null
                || !member.effectivePermissions().contains("PROJECT_VIEW")
                || !member.effectivePermissions().contains(permission.code())) throw denied();
        UUID activeBuildId = builds.activeBuildId(projectId);
        UUID buildId = requestedBuildId == null ? activeBuildId : requestedBuildId;
        if (buildId == null) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    ErrorCode.ACTIVE_BUILD_NOT_FOUND,
                    "Project has no active graph build");
        }
        var build = builds.scope(projectId, buildId);
        if (build == null || !"ACTIVE".equals(build.status())) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "Viewable graph build was not found");
        }
        boolean active = buildId.equals(activeBuildId) && build.active();
        return new ReadAccess(
                new Access(actorId, projectId, member.id(), buildId, member.role()),
                active,
                build.buildNumber());
    }

    private static ApiException denied() {
        return new ApiException(
                HttpStatus.FORBIDDEN,
                ErrorCode.PERMISSION_DENIED,
                "Active Project membership and graph permission required");
    }

    public record Access(
            UUID userId, UUID projectId, UUID memberId, UUID buildId, ProjectRole role) {
        public Access(UUID userId, UUID projectId, UUID memberId, UUID buildId) {
            this(userId, projectId, memberId, buildId, ProjectRole.OWNER);
        }
    }

    public record ReadAccess(Access access, boolean active, int buildNumber) {}
}
