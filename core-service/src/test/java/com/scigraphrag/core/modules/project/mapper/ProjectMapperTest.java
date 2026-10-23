package com.scigraphrag.core.modules.project.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import com.scigraphrag.core.modules.authorization.enums.PermissionEffect;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.project.dto.request.CreateInvitationRequest;
import com.scigraphrag.core.modules.project.dto.request.CreateProjectRequest;
import com.scigraphrag.core.modules.project.dto.request.CreateTopicProfileRequest;
import com.scigraphrag.core.modules.project.dto.request.PermissionOverrideInput;
import com.scigraphrag.core.modules.project.enums.*;
import com.scigraphrag.core.modules.project.service.InvitationService;
import com.scigraphrag.core.modules.project.service.MemberService;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

class ProjectMapperTest {
    private final ProjectMapper mapper = Mappers.getMapper(ProjectMapper.class);

    @Test
    void mapsProjectRequestAndCompleteNestedResponse() {
        UUID projectId = UUID.randomUUID();
        UUID domainId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Instant now = Instant.parse("2026-10-21T00:00:00Z");
        CreateProjectRequest request =
                new CreateProjectRequest(
                        "Project",
                        "Description",
                        domainId,
                        "Topic",
                        "A sufficiently detailed scope",
                        List.of("include"),
                        List.of("exclude"),
                        List.of("keyword"));
        ProjectService.ProjectDraft draft = mapper.toDraft(request);
        assertThat(draft.researchDomainId()).isEqualTo(domainId);

        ProjectService.TopicProfileView profile =
                new ProjectService.TopicProfileView(
                        UUID.randomUUID(),
                        projectId,
                        1,
                        domainId,
                        List.of(new ProjectService.DomainPathItem(domainId, "MED", "Medicine", 0)),
                        "Topic",
                        "Scope",
                        List.of("include"),
                        List.of("exclude"),
                        List.of("keyword"),
                        true,
                        "hash",
                        memberId,
                        now,
                        null);
        ProjectService.MembershipView membership =
                new ProjectService.MembershipView(
                        memberId,
                        projectId,
                        userId,
                        ProjectRole.OWNER,
                        MemberStatus.ACTIVE,
                        List.of("PROJECT_EDIT"),
                        now,
                        null);
        ProjectService.ProjectView project =
                new ProjectService.ProjectView(
                        projectId,
                        "Project",
                        "Description",
                        ProjectStatus.ACTIVE,
                        profile,
                        membership,
                        now,
                        now);
        ProjectService.ProjectPage page =
                new ProjectService.ProjectPage(
                        List.of(project), new ProjectService.PageView(0, 20, 1, 1, true, true));

        var response = mapper.toResponse(page);
        assertThat(response.items()).hasSize(1);
        assertThat(response.items().getFirst().activeTopicProfile().domainPath())
                .extracting(value -> value.code())
                .containsExactly("MED");
        assertThat(response.items().getFirst().currentMembership().permissionOverrides()).isEmpty();
        assertThat(response.page().totalElements()).isEqualTo(1);
    }

    @Test
    void mapsTopicDraftDomainTreeListsAndNullInputs() {
        UUID domainId = UUID.randomUUID();
        CreateTopicProfileRequest request =
                new CreateTopicProfileRequest(
                        domainId,
                        "Topic",
                        "A sufficiently detailed scope",
                        List.of("include"),
                        List.of("exclude"),
                        List.of("keyword"));
        assertThat(mapper.toDraft(request).researchDomainId()).isEqualTo(domainId);

        ProjectService.ResearchDomainView domain =
                new ProjectService.ResearchDomainView(
                        domainId, null, "MED", "Medicine", null, DomainStatus.ACTIVE, 0, List.of());
        assertThat(mapper.toDomainResponses(List.of(domain)))
                .extracting(value -> value.code())
                .containsExactly("MED");

        assertThat(mapper.toDraft((CreateProjectRequest) null)).isNull();
        assertThat(mapper.toDraft((CreateTopicProfileRequest) null)).isNull();
        assertThat(mapper.toResponse((ProjectService.DomainPathItem) null)).isNull();
        assertThat(mapper.toResponse((ProjectService.ResearchDomainView) null)).isNull();
        assertThat(mapper.toResponse((ProjectService.TopicProfileView) null)).isNull();
        assertThat(mapper.toResponse((ProjectService.MembershipView) null)).isNull();
        assertThat(mapper.toResponse((ProjectService.ProjectView) null)).isNull();
        assertThat(mapper.toResponse((ProjectService.PageView) null)).isNull();
        assertThat(mapper.toResponse((ProjectService.ProjectPage) null)).isNull();
        assertThat(mapper.toDomainResponses(null)).isNull();
        assertThat(mapper.toTopicProfileResponses(null)).isNull();
    }

    @Test
    void mapsInvitationDraftNestedPageAndNullInputs() {
        CreateInvitationRequest request =
                new CreateInvitationRequest(
                        "invitee@gmail.com",
                        InvitableProjectRole.CURATOR,
                        List.of(
                                new PermissionOverrideInput(
                                        "PAPER_VIEW", PermissionEffect.ALLOW, "Initial access")));

        InvitationService.InvitationDraft draft = mapper.toDraft(request);
        assertThat(draft.role()).isEqualTo(ProjectRole.CURATOR);
        assertThat(draft.permissionOverrides())
                .extracting(InvitationService.OverrideDraft::permissionCode)
                .containsExactly("PAPER_VIEW");

        Instant now = Instant.parse("2026-10-22T00:00:00Z");
        InvitationService.InvitationView invitation =
                new InvitationService.InvitationView(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "invitee@gmail.com",
                        ProjectRole.CURATOR,
                        InvitationStatus.PENDING,
                        draft.permissionOverrides(),
                        now.plusSeconds(3600),
                        now);
        var response =
                mapper.toResponse(
                        new InvitationService.InvitationPage(
                                List.of(invitation),
                                new ProjectService.PageView(0, 20, 1, 1, true, true)));
        assertThat(response.items()).hasSize(1);
        assertThat(response.items().getFirst().requestedPermissionOverrides())
                .extracting(value -> value.effect())
                .containsExactly(PermissionEffect.ALLOW);

        assertThat(mapper.toDraft((CreateInvitationRequest) null)).isNull();
        assertThat(mapper.toDraft((PermissionOverrideInput) null)).isNull();
        assertThat(mapper.toResponse((InvitationService.OverrideDraft) null)).isNull();
        assertThat(mapper.toResponse((InvitationService.InvitationView) null)).isNull();
        assertThat(mapper.toResponse((InvitationService.InvitationPage) null)).isNull();
    }

    @Test
    void mapsMemberPagePermissionOverridesAndCatalog() {
        Instant now = Instant.parse("2026-10-22T00:00:00Z");
        MemberService.MemberView member =
                new MemberService.MemberView(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "Member",
                        "member@gmail.com",
                        ProjectRole.RESEARCHER,
                        MemberStatus.ACTIVE,
                        List.of("PAPER_VIEW"),
                        List.of(
                                new ProjectPermissionService.OverrideView(
                                        "PAPER_VIEW", PermissionEffect.ALLOW, "Explicit", now)),
                        now,
                        null);
        var page =
                mapper.toResponse(
                        new MemberService.MemberPage(
                                List.of(member),
                                new ProjectService.PageView(0, 20, 1, 1, true, true)));
        assertThat(page.items().getFirst().permissionOverrides())
                .extracting(value -> value.permissionCode())
                .containsExactly("PAPER_VIEW");

        var permission =
                mapper.toResponse(
                        new ProjectPermissionService.PermissionDefinitionView(
                                "PAPER_VIEW",
                                "View papers",
                                null,
                                "PROJECT",
                                true,
                                PermissionEffect.ALLOW,
                                PermissionEffect.ALLOW,
                                PermissionEffect.DENY));
        assertThat(permission.roleDefaults().OWNER()).isEqualTo(PermissionEffect.ALLOW);
        assertThat(mapper.toResponse((MemberService.MemberView) null)).isNull();
        assertThat(mapper.toResponse((ProjectPermissionService.OverrideView) null)).isNull();
        assertThat(mapper.toResponse((MemberService.MemberPage) null)).isNull();
        assertThat(mapper.toResponse((ProjectPermissionService.PermissionDefinitionView) null))
                .isNull();
        assertThat(mapper.toPermissionResponses(null)).isNull();
    }
}
