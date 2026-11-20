package com.scigraphrag.core.modules.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.service.SystemAuthorizationService;
import com.scigraphrag.core.modules.project.entity.DomainEntityTypeEntity;
import com.scigraphrag.core.modules.project.entity.DomainRelationTypeEntity;
import com.scigraphrag.core.modules.project.entity.ResearchDomainEntity;
import com.scigraphrag.core.modules.project.enums.DomainStatus;
import com.scigraphrag.core.modules.project.repository.*;
import com.scigraphrag.core.modules.project.repository.AdminIdempotencyRecordJpaRepository;
import com.scigraphrag.core.modules.project.service.impl.DomainAdministrationServiceImpl;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DomainAdministrationServiceTest {
    private final UUID actorId = UUID.randomUUID();
    private final UUID domainId = UUID.randomUUID();
    private final SystemAuthorizationService authorization = mock(SystemAuthorizationService.class);
    private final ResearchDomainJpaRepository domains = mock(ResearchDomainJpaRepository.class);
    private final DomainEntityTypeJpaRepository entityTypes =
            mock(DomainEntityTypeJpaRepository.class);
    private final DomainRelationTypeJpaRepository relationTypes =
            mock(DomainRelationTypeJpaRepository.class);
    private final DomainOntologyReleaseJpaRepository releases =
            mock(DomainOntologyReleaseJpaRepository.class);
    private final AuditService audit = mock(AuditService.class);
    private final AdminIdempotencyRecordJpaRepository idempotency =
            mock(AdminIdempotencyRecordJpaRepository.class);
    private final DomainAdministrationService service =
            new DomainAdministrationServiceImpl(
                    authorization,
                    domains,
                    entityTypes,
                    relationTypes,
                    releases,
                    audit,
                    Clock.systemUTC(),
                    idempotency);

    @BeforeEach
    void authorize() {
        when(domains.existsById(domainId)).thenReturn(true);
        when(releases.findAllByResearchDomainIdOrderByCreatedAtDescReleaseVersionDesc(domainId))
                .thenReturn(List.of());
    }

    @Test
    void listsActiveAndInactiveCatalogForAdministrator() {
        ResearchDomainEntity active = domain(domainId, null, "active", DomainStatus.ACTIVE, 1);
        ResearchDomainEntity inactive =
                domain(UUID.randomUUID(), domainId, "inactive", DomainStatus.INACTIVE, 2);
        when(domains.findAll()).thenReturn(List.of(inactive, active));

        var result = service.listDomains(actorId);

        assertThat(result)
                .singleElement()
                .satisfies(
                        root -> {
                            assertThat(root.code()).isEqualTo("active");
                            assertThat(root.children())
                                    .singleElement()
                                    .extracting("status")
                                    .isEqualTo(DomainStatus.INACTIVE);
                        });
        verify(authorization).requireAdministrator(actorId);
    }

    @Test
    void readsExplicitOntologyReleaseWithoutMutation() {
        DomainEntityTypeEntity entity = ontologyEntity("v1", "GENE");
        DomainRelationTypeEntity relation = ontologyRelation("v1", "INTERACTS_WITH");
        when(entityTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, "v1"))
                .thenReturn(List.of(entity));
        when(relationTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, "v1"))
                .thenReturn(List.of(relation));

        var result = service.getOntology(actorId, domainId, " v1 ");

        assertThat(result.releaseVersion()).isEqualTo("v1");
        assertThat(result.entityTypes()).singleElement().extracting("code").isEqualTo("GENE");
        assertThat(result.relationTypes())
                .singleElement()
                .extracting("code")
                .isEqualTo("INTERACTS_WITH");
    }

    @Test
    void resolvesLatestOntologyReleaseAcrossTypeCatalogs() {
        DomainEntityTypeEntity entity = ontologyEntity("v1", "GENE");
        DomainRelationTypeEntity relation = ontologyRelation("v2", "INTERACTS_WITH");
        when(entityTypes.findTopByResearchDomainIdOrderByCreatedAtDescReleaseVersionDesc(domainId))
                .thenReturn(Optional.of(entity));
        when(relationTypes.findTopByResearchDomainIdOrderByCreatedAtDescReleaseVersionDesc(
                        domainId))
                .thenReturn(Optional.of(relation));
        when(entityTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, "v2"))
                .thenReturn(List.of());
        when(relationTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, "v2"))
                .thenReturn(List.of(relation));

        assertThat(service.getOntology(actorId, domainId, null).releaseVersion()).isEqualTo("v2");
    }

    @Test
    void deniesProjectRoleBeforeDomainPersistenceAccess() {
        doThrow(
                        new ApiException(
                                org.springframework.http.HttpStatus.FORBIDDEN,
                                ErrorCode.ADMIN_REQUIRED,
                                "Active Administrator role is required"))
                .when(authorization)
                .requireAdministrator(actorId);

        assertThatThrownBy(() -> service.listDomains(actorId))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.ADMIN_REQUIRED);
        verifyNoInteractions(domains, entityTypes, relationTypes);
    }

    private ResearchDomainEntity domain(
            UUID id, UUID parentId, String code, DomainStatus status, int order) {
        ResearchDomainEntity value = mock(ResearchDomainEntity.class);
        when(value.getId()).thenReturn(id);
        when(value.getParentId()).thenReturn(parentId);
        when(value.getCode()).thenReturn(code);
        when(value.getName()).thenReturn(code);
        when(value.getStatus()).thenReturn(status);
        when(value.getDisplayOrder()).thenReturn(order);
        return value;
    }

    private DomainEntityTypeEntity ontologyEntity(String release, String code) {
        DomainEntityTypeEntity value = mock(DomainEntityTypeEntity.class);
        when(value.getId()).thenReturn(UUID.randomUUID());
        when(value.getReleaseVersion()).thenReturn(release);
        when(value.getCode()).thenReturn(code);
        when(value.getName()).thenReturn(code);
        when(value.getStatus()).thenReturn(DomainStatus.ACTIVE);
        when(value.getCreatedAt()).thenReturn(Instant.parse("2026-11-09T00:00:00Z"));
        return value;
    }

    private DomainRelationTypeEntity ontologyRelation(String release, String code) {
        DomainRelationTypeEntity value = mock(DomainRelationTypeEntity.class);
        when(value.getId()).thenReturn(UUID.randomUUID());
        when(value.getReleaseVersion()).thenReturn(release);
        when(value.getCode()).thenReturn(code);
        when(value.getName()).thenReturn(code);
        when(value.getStatus()).thenReturn(DomainStatus.ACTIVE);
        when(value.getCreatedAt()).thenReturn(Instant.parse("2026-11-10T00:00:00Z"));
        return value;
    }
}
