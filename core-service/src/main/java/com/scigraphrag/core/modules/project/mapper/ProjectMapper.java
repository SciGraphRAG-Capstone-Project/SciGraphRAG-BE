package com.scigraphrag.core.modules.project.mapper;

import com.scigraphrag.core.config.mapping.CoreMapperConfig;
import com.scigraphrag.core.modules.project.dto.request.CreateInvitationRequest;
import com.scigraphrag.core.modules.project.dto.request.CreateProjectRequest;
import com.scigraphrag.core.modules.project.dto.request.CreateTopicProfileRequest;
import com.scigraphrag.core.modules.project.dto.request.PermissionOverrideInput;
import com.scigraphrag.core.modules.project.dto.response.*;
import com.scigraphrag.core.modules.project.service.InvitationService;
import com.scigraphrag.core.modules.project.service.MemberService;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.util.List;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(config = CoreMapperConfig.class)
public interface ProjectMapper {
    ProjectService.ProjectDraft toDraft(CreateProjectRequest request);

    ProjectService.TopicProfileDraft toDraft(CreateTopicProfileRequest request);

    InvitationService.InvitationDraft toDraft(CreateInvitationRequest request);

    InvitationService.OverrideDraft toDraft(PermissionOverrideInput request);

    PermissionOverrideInputResponse toResponse(InvitationService.OverrideDraft source);

    ProjectInvitationResponse toResponse(InvitationService.InvitationView source);

    InvitationPageResponse toResponse(InvitationService.InvitationPage source);

    DomainPathItemResponse toResponse(ProjectService.DomainPathItem source);

    ResearchDomainResponse toResponse(ProjectService.ResearchDomainView source);

    TopicProfileResponse toResponse(ProjectService.TopicProfileView source);

    @Mapping(target = "userDisplayName", expression = "java(null)")
    @Mapping(target = "userEmail", expression = "java(null)")
    @Mapping(target = "permissionOverrides", expression = "java(java.util.List.of())")
    ProjectMembershipResponse toResponse(ProjectService.MembershipView source);

    ProjectMembershipResponse toResponse(MemberService.MemberView source);

    PermissionOverrideResponse toResponse(
            com.scigraphrag.core.modules.authorization.service.ProjectPermissionService.OverrideView
                    source);

    MemberPageResponse toResponse(MemberService.MemberPage source);

    default PermissionDefinitionResponse toResponse(
            com.scigraphrag.core.modules.authorization.service.ProjectPermissionService
                            .PermissionDefinitionView
                    source) {
        if (source == null) return null;
        return new PermissionDefinitionResponse(
                source.code(),
                source.name(),
                source.description(),
                source.resourceScope(),
                source.active(),
                new RoleDefaultsResponse(
                        source.ownerDefault(),
                        source.researcherDefault(),
                        source.curatorDefault()));
    }

    default List<PermissionDefinitionResponse> toPermissionResponses(
            List<
                            com.scigraphrag.core.modules.authorization.service
                                    .ProjectPermissionService.PermissionDefinitionView>
                    source) {
        return source == null ? null : source.stream().map(this::toResponse).toList();
    }

    ProjectResponse toResponse(ProjectService.ProjectView source);

    PageMetadataResponse toResponse(ProjectService.PageView source);

    ProjectPageResponse toResponse(ProjectService.ProjectPage source);

    List<ResearchDomainResponse> toDomainResponses(List<ProjectService.ResearchDomainView> source);

    List<TopicProfileResponse> toTopicProfileResponses(
            List<ProjectService.TopicProfileView> source);
}
