package com.scigraphrag.core.modules.project.service;

import com.scigraphrag.core.modules.project.enums.DomainStatus;
import com.scigraphrag.core.modules.project.enums.OntologyReleaseStatus;
import java.util.List;
import java.util.UUID;

public interface DomainAdministrationService {
    List<ProjectService.ResearchDomainView> listDomains(UUID actorUserId);

    DomainOntologyView getOntology(UUID actorUserId, UUID domainId, String releaseVersion);

    List<DomainOntologyView> listReleases(UUID actorUserId, UUID domainId);

    ProjectService.ResearchDomainView createDomain(
            UUID actorUserId, DomainDraft draft, String idempotencyKey);

    ProjectService.ResearchDomainView updateDomain(
            UUID actorUserId, UUID domainId, DomainDraft draft);

    ProjectService.ResearchDomainView changeDomainStatus(
            UUID actorUserId, UUID domainId, DomainStatus status);

    DomainOntologyView createRelease(
            UUID actorUserId, UUID domainId, OntologyDraft draft, String idempotencyKey);

    DomainOntologyView updateDraftRelease(
            UUID actorUserId, UUID domainId, String releaseVersion, OntologyDraft draft);

    DomainOntologyView importTypes(
            UUID actorUserId,
            UUID domainId,
            String releaseVersion,
            ImportDraft draft,
            String idempotencyKey);

    DomainOntologyView publishRelease(UUID actorUserId, UUID domainId, String releaseVersion);

    DomainOntologyView changeReleaseStatus(
            UUID actorUserId, UUID domainId, String releaseVersion, OntologyReleaseStatus status);

    void deleteDraftRelease(UUID actorUserId, UUID domainId, String releaseVersion);

    record DomainDraft(
            UUID parentId,
            String code,
            String name,
            String description,
            DomainStatus status,
            int displayOrder) {}

    record OntologyDraft(
            String releaseVersion, List<TypeDraft> entityTypes, List<TypeDraft> relationTypes) {}

    record TypeDraft(String code, String name, String description) {}

    record ImportDraft(List<ImportTypeDraft> entityTypes, List<ImportTypeDraft> relationTypes) {}

    record ImportTypeDraft(String name, String description) {}

    record OntologyTypeView(
            UUID id, String code, String name, String description, DomainStatus status) {}

    record DomainOntologyView(
            UUID domainId,
            String releaseVersion,
            OntologyReleaseStatus releaseStatus,
            List<OntologyTypeView> entityTypes,
            List<OntologyTypeView> relationTypes) {}
}
