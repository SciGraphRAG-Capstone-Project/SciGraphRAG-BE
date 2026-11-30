package com.scigraphrag.core.modules.project.mapper;

import com.scigraphrag.core.config.mapping.CoreMapperConfig;
import com.scigraphrag.core.modules.project.dto.request.CreateInvitationRequest;
import com.scigraphrag.core.modules.project.dto.request.CreateOntologyReleaseRequest;
import com.scigraphrag.core.modules.project.dto.request.CreateProjectRequest;
import com.scigraphrag.core.modules.project.dto.request.CreateResearchDomainRequest;
import com.scigraphrag.core.modules.project.dto.request.OntologyTypeInput;
import com.scigraphrag.core.modules.project.dto.request.PermissionOverrideInput;
import com.scigraphrag.core.modules.project.dto.request.UpdateResearchDomainRequest;
import com.scigraphrag.core.modules.project.dto.response.*;
import com.scigraphrag.core.modules.project.service.DomainAdministrationService;
import com.scigraphrag.core.modules.project.service.InvitationService;
import com.scigraphrag.core.modules.project.service.MemberService;
import com.scigraphrag.core.modules.project.service.OwnershipTransferService;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.util.List;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(config = CoreMapperConfig.class)
public interface ProjectMapper {
    ProjectService.ProjectDraft toDraft(CreateProjectRequest request);

    InvitationService.InvitationDraft toDraft(CreateInvitationRequest request);

    InvitationService.OverrideDraft toDraft(PermissionOverrideInput request);

    default DomainAdministrationService.DomainDraft toDomainDraft(
            CreateResearchDomainRequest request) {
        return new DomainAdministrationService.DomainDraft(
                request.parentId(),
                request.code(),
                request.name(),
                request.description(),
                request.status(),
                request.displayOrder());
    }

    default DomainAdministrationService.DomainDraft toDomainDraft(
            UpdateResearchDomainRequest request) {
        return new DomainAdministrationService.DomainDraft(
                request.parentId(),
                request.code(),
                request.name(),
                request.description(),
                null,
                request.displayOrder());
    }

    default DomainAdministrationService.OntologyDraft toOntologyDraft(
            CreateOntologyReleaseRequest request) {
        return new DomainAdministrationService.OntologyDraft(
                request.releaseVersion(),
                request.entityTypes().stream().map(this::toTypeDraft).toList(),
                request.relationTypes().stream().map(this::toTypeDraft).toList());
    }

    default DomainAdministrationService.TypeDraft toTypeDraft(OntologyTypeInput input) {
        return new DomainAdministrationService.TypeDraft(
                input.code(), input.name(), input.description());
    }

    PermissionOverrideInputResponse toResponse(InvitationService.OverrideDraft source);

    ProjectInvitationResponse toResponse(InvitationService.InvitationView source);

    ProjectInvitationPreviewResponse toResponse(InvitationService.InvitationPreview source);

    InvitationPageResponse toResponse(InvitationService.InvitationPage source);

    ResearchDomainResponse toResponse(ProjectService.ResearchDomainView source);

    @Mapping(target = "userDisplayName", expression = "java(null)")
    @Mapping(target = "userEmail", expression = "java(null)")
    @Mapping(target = "permissionOverrides", expression = "java(java.util.List.of())")
    ProjectMembershipResponse toResponse(ProjectService.MembershipView source);

    ProjectMembershipResponse toResponse(MemberService.MemberView source);

    PermissionOverrideResponse toResponse(
            com.scigraphrag.core.modules.authorization.service.ProjectPermissionService.OverrideView
                    source);

    MemberPageResponse toResponse(MemberService.MemberPage source);

    OwnershipTransferResponse toResponse(OwnershipTransferService.TransferView source);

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
                source.protectedPermission(),
                source.customizable(),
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

    OntologyTypeResponse toResponse(DomainAdministrationService.OntologyTypeView source);

    DomainOntologyResponse toResponse(DomainAdministrationService.DomainOntologyView source);
}
