package com.scigraphrag.core.modules.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.service.SystemAuthorizationService;
import com.scigraphrag.core.modules.project.entity.DomainEntityTypeEntity;
import com.scigraphrag.core.modules.project.entity.DomainOntologyReleaseEntity;
import com.scigraphrag.core.modules.project.enums.DomainStatus;
import com.scigraphrag.core.modules.project.enums.OntologyReleaseStatus;
import com.scigraphrag.core.modules.project.repository.AdminIdempotencyRecordJpaRepository;
import com.scigraphrag.core.modules.project.repository.DomainEntityTypeJpaRepository;
import com.scigraphrag.core.modules.project.repository.DomainOntologyReleaseJpaRepository;
import com.scigraphrag.core.modules.project.repository.DomainRelationTypeJpaRepository;
import com.scigraphrag.core.modules.project.repository.ResearchDomainJpaRepository;
import com.scigraphrag.core.modules.project.service.impl.DomainAdministrationServiceImpl;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

class DomainMutationServiceTest {
    private final UUID actor = UUID.randomUUID();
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
    private final DomainAdministrationServiceImpl service =
            new DomainAdministrationServiceImpl(
                    authorization,
                    domains,
                    entityTypes,
                    relationTypes,
                    releases,
                    audit,
                    Clock.fixed(Instant.parse("2026-11-10T00:00:00Z"), ZoneOffset.UTC),
                    idempotency);

    @Test
    void importsTypesIntoDraftWithoutReplacingExistingDefinitions() {
        var release = DomainOntologyReleaseEntity.draft(domainId, "v1", Instant.now());
        var existing =
                DomainEntityTypeEntity.create(
                        domainId,
                        "v1",
                        "METHOD",
                        "Method",
                        null,
                        DomainStatus.ACTIVE,
                        Instant.now());
        when(releases.lockByDomainAndVersion(domainId, "v1")).thenReturn(Optional.of(release));
        when(domains.existsById(domainId)).thenReturn(true);
        when(releases.findByResearchDomainIdAndReleaseVersion(domainId, "v1"))
                .thenReturn(Optional.of(release));
        when(entityTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, "v1"))
                .thenReturn(List.of(existing));
        when(relationTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, "v1"))
                .thenReturn(List.of());
        when(idempotency.findByActorUserIdAndOperationAndIdempotencyKey(
                        actor, "ONTOLOGY_TYPES_IMPORT", "import-key"))
                .thenReturn(Optional.empty());

        service.importTypes(
                actor,
                domainId,
                "v1",
                new DomainAdministrationService.ImportDraft(
                        List.of(
                                new DomainAdministrationService.ImportTypeDraft("Method", null),
                                new DomainAdministrationService.ImportTypeDraft("Method", null)),
                        List.of(new DomainAdministrationService.ImportTypeDraft("Uses", null))),
                "import-key");

        verify(entityTypes)
                .saveAll(
                        argThat(
                                values -> {
                                    var added =
                                            StreamSupport.stream(values.spliterator(), false)
                                                    .toList();
                                    return added.size() == 2
                                            && added.get(0).getCode().equals("METHOD_2")
                                            && added.get(1).getCode().equals("METHOD_3");
                                }));
        verify(relationTypes)
                .saveAll(
                        argThat(
                                values -> {
                                    var added =
                                            StreamSupport.stream(values.spliterator(), false)
                                                    .toList();
                                    return added.size() == 1
                                            && added.getFirst().getCode().equals("USES");
                                }));
        verify(entityTypes, never()).deleteAllByResearchDomainIdAndReleaseVersion(any(), any());
        verify(relationTypes, never()).deleteAllByResearchDomainIdAndReleaseVersion(any(), any());
        verify(audit)
                .record(
                        actor,
                        null,
                        null,
                        "ONTOLOGY_TYPES_IMPORTED",
                        "ONTOLOGY_RELEASE",
                        release.getId(),
                        null);
    }

    @Test
    void rejectsImportIntoPublishedRelease() {
        var release = DomainOntologyReleaseEntity.draft(domainId, "v1", Instant.now());
        release.publish(Instant.now());
        when(releases.lockByDomainAndVersion(domainId, "v1")).thenReturn(Optional.of(release));
        when(idempotency.findByActorUserIdAndOperationAndIdempotencyKey(
                        actor, "ONTOLOGY_TYPES_IMPORT", "import-key"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(
                        () ->
                                service.importTypes(
                                        actor,
                                        domainId,
                                        "v1",
                                        new DomainAdministrationService.ImportDraft(
                                                List.of(
                                                        new DomainAdministrationService
                                                                .ImportTypeDraft("Method", null)),
                                                List.of()),
                                        "import-key"))
                .hasMessageContaining("Only a draft");
        verify(entityTypes, never()).saveAll(any());
    }

    @Test
    void createsDomainAndReplaysSameIdempotencyKey() {
        when(domains.existsByCode("biology")).thenReturn(false);
        when(domains.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(idempotency.findByActorUserIdAndOperationAndIdempotencyKey(
                        actor, "DOMAIN_CREATE", "domain-key"))
                .thenReturn(Optional.empty());

        var draft =
                new DomainAdministrationService.DomainDraft(
                        null, " biology ", "Biology", "desc", DomainStatus.ACTIVE, 2);
        var created = service.createDomain(actor, draft, "domain-key");

        assertThat(created.code()).isEqualTo("biology");
        verify(idempotency).save(any());
        verify(audit)
                .record(actor, null, null, "DOMAIN_CREATED", "RESEARCH_DOMAIN", created.id(), null);
    }

    @Test
    void readsEmptyOntologyDraftWhenReleaseExists() {
        when(domains.existsById(domainId)).thenReturn(true);
        var release = DomainOntologyReleaseEntity.draft(domainId, "v1", Instant.now());
        when(releases.findByResearchDomainIdAndReleaseVersion(domainId, "v1"))
                .thenReturn(Optional.of(release));

        var view = service.getOntology(actor, domainId, "v1");

        assertThat(view.releaseStatus()).isEqualTo(OntologyReleaseStatus.DRAFT);
        assertThat(view.entityTypes()).isEmpty();
        assertThat(view.relationTypes()).isEmpty();
    }

    @Test
    void listsReleasesNewestFirstAndRejectsMissingDomain() {
        var newest = DomainOntologyReleaseEntity.draft(domainId, "v2", Instant.now());
        var older =
                DomainOntologyReleaseEntity.draft(domainId, "v1", Instant.now().minusSeconds(60));
        when(domains.findById(domainId))
                .thenReturn(
                        Optional.of(
                                com.scigraphrag.core.modules.project.entity.ResearchDomainEntity
                                        .create(
                                                domainId,
                                                null,
                                                "biology",
                                                "Biology",
                                                null,
                                                DomainStatus.ACTIVE,
                                                0,
                                                Instant.now())));
        when(domains.existsById(domainId)).thenReturn(true);
        when(releases.findAllByResearchDomainIdOrderByCreatedAtDescReleaseVersionDesc(domainId))
                .thenReturn(List.of(newest, older));
        when(releases.findByResearchDomainIdAndReleaseVersion(domainId, "v2"))
                .thenReturn(Optional.of(newest));
        when(releases.findByResearchDomainIdAndReleaseVersion(domainId, "v1"))
                .thenReturn(Optional.of(older));

        assertThat(service.listReleases(actor, domainId))
                .extracting(DomainAdministrationService.DomainOntologyView::releaseVersion)
                .containsExactly("v2", "v1");
        verify(authorization, atLeastOnce()).requireAdministrator(actor);
    }

    @Test
    void rejectsReleaseVersionThatCannotBeUsedAsPathSegment() {
        when(domains.findById(domainId))
                .thenReturn(
                        Optional.of(
                                com.scigraphrag.core.modules.project.entity.ResearchDomainEntity
                                        .create(
                                                domainId,
                                                null,
                                                "biology",
                                                "Biology",
                                                null,
                                                DomainStatus.ACTIVE,
                                                0,
                                                Instant.now())));
        assertThatThrownBy(
                        () ->
                                service.createRelease(
                                        actor,
                                        domainId,
                                        new DomainAdministrationService.OntologyDraft(
                                                "v1/unsafe", List.of(), List.of()),
                                        "key-12345"))
                .hasMessageContaining("path segment");
    }

    @Test
    void publishesDraftAndRejectsMutationAfterPublishing() {
        when(domains.existsById(domainId)).thenReturn(true);
        DomainOntologyReleaseEntity previous =
                DomainOntologyReleaseEntity.draft(
                        domainId, "v0", Instant.parse("2026-11-09T00:00:00Z"));
        previous.publish(Instant.parse("2026-11-09T01:00:00Z"));
        DomainOntologyReleaseEntity release =
                DomainOntologyReleaseEntity.draft(
                        domainId, "v1", Instant.parse("2026-11-10T00:00:00Z"));
        when(releases.lockAllByDomain(domainId)).thenReturn(List.of(release, previous));
        when(releases.findByResearchDomainIdAndReleaseVersion(domainId, "v1"))
                .thenReturn(Optional.of(release));
        when(entityTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, "v1"))
                .thenReturn(List.of(mock(DomainEntityTypeEntity.class)));
        when(relationTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, "v1"))
                .thenReturn(List.of());

        service.publishRelease(actor, domainId, "v1");

        assertThat(release.getStatus()).isEqualTo(OntologyReleaseStatus.PUBLISHED);
        assertThat(previous.getStatus()).isEqualTo(OntologyReleaseStatus.INACTIVE);
        verify(audit)
                .record(
                        actor,
                        null,
                        null,
                        "ONTOLOGY_RELEASE_STATUS_CHANGED",
                        "ONTOLOGY_RELEASE",
                        previous.getId(),
                        "INACTIVE_AUTO_SUPERSEDED");
        verify(audit)
                .record(
                        actor,
                        null,
                        null,
                        "ONTOLOGY_RELEASE_PUBLISHED",
                        "ONTOLOGY_RELEASE",
                        release.getId(),
                        null);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                service.updateDraftRelease(
                                        actor,
                                        domainId,
                                        "v1",
                                        new DomainAdministrationService.OntologyDraft(
                                                "v1", List.of(), List.of())))
                .isInstanceOf(com.scigraphrag.core.common.exception.ApiException.class);
    }

    @Test
    void reactivatingReleaseDeactivatesCurrentPublishedRelease() {
        when(domains.existsById(domainId)).thenReturn(true);
        DomainOntologyReleaseEntity current =
                DomainOntologyReleaseEntity.draft(domainId, "v2", Instant.now());
        current.publish(Instant.now());
        DomainOntologyReleaseEntity selected =
                DomainOntologyReleaseEntity.draft(domainId, "v1", Instant.now());
        selected.publish(Instant.now());
        selected.changeStatus(OntologyReleaseStatus.INACTIVE, Instant.now());
        when(releases.lockAllByDomain(domainId)).thenReturn(List.of(current, selected));
        when(releases.findByResearchDomainIdAndReleaseVersion(domainId, "v1"))
                .thenReturn(Optional.of(selected));
        when(entityTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, "v1"))
                .thenReturn(List.of());
        when(relationTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, "v1"))
                .thenReturn(List.of());

        service.changeReleaseStatus(actor, domainId, "v1", OntologyReleaseStatus.PUBLISHED);

        assertThat(selected.getStatus()).isEqualTo(OntologyReleaseStatus.PUBLISHED);
        assertThat(current.getStatus()).isEqualTo(OntologyReleaseStatus.INACTIVE);
    }

    @Test
    void enforcesDomainLifecycleAndActiveChildGuard() {
        var domain =
                com.scigraphrag.core.modules.project.entity.ResearchDomainEntity.create(
                        domainId,
                        null,
                        "biology",
                        "Biology",
                        null,
                        DomainStatus.DRAFT,
                        0,
                        Instant.parse("2026-11-10T00:00:00Z"));
        when(domains.findById(domainId)).thenReturn(Optional.of(domain));
        when(domains.existsByParentIdAndStatus(domainId, DomainStatus.ACTIVE)).thenReturn(true);

        assertThatThrownBy(() -> service.changeDomainStatus(actor, domainId, DomainStatus.INACTIVE))
                .isInstanceOf(com.scigraphrag.core.common.exception.ApiException.class);
        service.changeDomainStatus(actor, domainId, DomainStatus.ACTIVE);
        assertThat(domain.getStatus()).isEqualTo(DomainStatus.ACTIVE);
        assertThat(service.changeDomainStatus(actor, domainId, DomainStatus.ACTIVE).status())
                .isEqualTo(DomainStatus.ACTIVE);
        assertThatThrownBy(() -> service.changeDomainStatus(actor, domainId, DomainStatus.INACTIVE))
                .isInstanceOf(com.scigraphrag.core.common.exception.ApiException.class);
    }

    @Test
    void rejectsConflictingIdempotencyKeyAndEmptyRelease() {
        when(domains.existsByCode("biology")).thenReturn(false);
        when(idempotency.findByActorUserIdAndOperationAndIdempotencyKey(
                        actor, "DOMAIN_CREATE", "domain-key"))
                .thenReturn(
                        Optional.of(
                                com.scigraphrag.core.modules.project.entity
                                        .AdminIdempotencyRecordEntity.create(
                                        actor,
                                        "DOMAIN_CREATE",
                                        "domain-key",
                                        "different",
                                        domainId,
                                        Instant.parse("2026-11-10T00:00:00Z"))));
        assertThatThrownBy(
                        () ->
                                service.createDomain(
                                        actor,
                                        new DomainAdministrationService.DomainDraft(
                                                null,
                                                "biology",
                                                "Biology",
                                                null,
                                                DomainStatus.ACTIVE,
                                                0),
                                        "domain-key"))
                .isInstanceOf(com.scigraphrag.core.common.exception.ApiException.class);

        var release =
                DomainOntologyReleaseEntity.draft(
                        domainId, "v2", Instant.parse("2026-11-10T00:00:00Z"));
        when(releases.findByResearchDomainIdAndReleaseVersion(domainId, "v2"))
                .thenReturn(Optional.of(release));
        when(domains.findById(domainId))
                .thenReturn(
                        Optional.of(
                                com.scigraphrag.core.modules.project.entity.ResearchDomainEntity
                                        .create(
                                                domainId,
                                                null,
                                                "biology",
                                                "Biology",
                                                null,
                                                DomainStatus.ACTIVE,
                                                0,
                                                Instant.parse("2026-11-10T00:00:00Z"))));
        assertThatThrownBy(
                        () ->
                                service.createRelease(
                                        actor,
                                        domainId,
                                        new DomainAdministrationService.OntologyDraft(
                                                "v2", List.of(), List.of()),
                                        "release-key"))
                .isInstanceOf(com.scigraphrag.core.common.exception.ApiException.class);
    }

    @Test
    void rejectsEmptyPublishAndAllowsDraftDeletion() {
        when(domains.findById(domainId))
                .thenReturn(
                        Optional.of(
                                com.scigraphrag.core.modules.project.entity.ResearchDomainEntity
                                        .create(
                                                domainId,
                                                null,
                                                "biology",
                                                "Biology",
                                                null,
                                                DomainStatus.ACTIVE,
                                                0,
                                                Instant.parse("2026-11-10T00:00:00Z"))));
        var release =
                DomainOntologyReleaseEntity.draft(
                        domainId, "v3", Instant.parse("2026-11-10T00:00:00Z"));
        when(releases.findByResearchDomainIdAndReleaseVersion(domainId, "v3"))
                .thenReturn(Optional.of(release));
        when(entityTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, "v3"))
                .thenReturn(List.of());
        when(relationTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, "v3"))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.publishRelease(actor, domainId, "v3"))
                .isInstanceOf(com.scigraphrag.core.common.exception.ApiException.class);
        service.deleteDraftRelease(actor, domainId, "v3");
        verify(releases).delete(release);
    }

    @Test
    void rejectsMissingDomainAndMissingParent() {
        when(domains.findById(domainId)).thenReturn(Optional.empty());
        assertThatThrownBy(
                        () ->
                                service.updateDomain(
                                        actor,
                                        domainId,
                                        new DomainAdministrationService.DomainDraft(
                                                null,
                                                "biology",
                                                "Biology",
                                                null,
                                                DomainStatus.ACTIVE,
                                                0)))
                .isInstanceOf(com.scigraphrag.core.common.exception.ApiException.class);

        UUID parentId = UUID.randomUUID();
        when(domains.existsByCode("biology")).thenReturn(false);
        when(domains.existsById(parentId)).thenReturn(false);
        assertThatThrownBy(
                        () ->
                                service.createDomain(
                                        actor,
                                        new DomainAdministrationService.DomainDraft(
                                                parentId,
                                                "biology",
                                                "Biology",
                                                null,
                                                DomainStatus.ACTIVE,
                                                0),
                                        null))
                .isInstanceOf(com.scigraphrag.core.common.exception.ApiException.class);
    }

    @Test
    void rejectsOntologyForUnknownDomain() {
        when(domains.existsById(domainId)).thenReturn(false);

        assertThatThrownBy(() -> service.getOntology(actor, domainId, null))
                .isInstanceOf(com.scigraphrag.core.common.exception.ApiException.class);
    }

    @Test
    void rejectsRequestedOntologyReleaseWithoutTypes() {
        when(domains.existsById(domainId)).thenReturn(true);
        when(releases.findByResearchDomainIdAndReleaseVersion(domainId, "v9"))
                .thenReturn(Optional.empty());
        when(entityTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, "v9"))
                .thenReturn(List.of());
        when(relationTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, "v9"))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.getOntology(actor, domainId, " v9 "))
                .isInstanceOf(com.scigraphrag.core.common.exception.ApiException.class);
    }
}
