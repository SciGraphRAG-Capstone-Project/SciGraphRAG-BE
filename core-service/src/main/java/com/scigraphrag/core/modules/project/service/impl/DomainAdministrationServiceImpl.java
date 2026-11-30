package com.scigraphrag.core.modules.project.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.service.SystemAuthorizationService;
import com.scigraphrag.core.modules.project.entity.AdminIdempotencyRecordEntity;
import com.scigraphrag.core.modules.project.entity.DomainEntityTypeEntity;
import com.scigraphrag.core.modules.project.entity.DomainOntologyReleaseEntity;
import com.scigraphrag.core.modules.project.entity.DomainRelationTypeEntity;
import com.scigraphrag.core.modules.project.entity.ResearchDomainEntity;
import com.scigraphrag.core.modules.project.enums.DomainStatus;
import com.scigraphrag.core.modules.project.enums.OntologyReleaseStatus;
import com.scigraphrag.core.modules.project.repository.AdminIdempotencyRecordJpaRepository;
import com.scigraphrag.core.modules.project.repository.DomainEntityTypeJpaRepository;
import com.scigraphrag.core.modules.project.repository.DomainOntologyReleaseJpaRepository;
import com.scigraphrag.core.modules.project.repository.DomainRelationTypeJpaRepository;
import com.scigraphrag.core.modules.project.repository.ResearchDomainJpaRepository;
import com.scigraphrag.core.modules.project.service.DomainAdministrationService;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DomainAdministrationServiceImpl implements DomainAdministrationService {
    private static final UUID ROOT = new UUID(0, 0);

    private final SystemAuthorizationService authorization;
    private final ResearchDomainJpaRepository domains;
    private final DomainEntityTypeJpaRepository entityTypes;
    private final DomainRelationTypeJpaRepository relationTypes;
    private final DomainOntologyReleaseJpaRepository releases;
    private final AuditService audit;
    private final java.time.Clock clock;
    private final AdminIdempotencyRecordJpaRepository idempotency;

    public DomainAdministrationServiceImpl(
            SystemAuthorizationService authorization,
            ResearchDomainJpaRepository domains,
            DomainEntityTypeJpaRepository entityTypes,
            DomainRelationTypeJpaRepository relationTypes,
            DomainOntologyReleaseJpaRepository releases,
            AuditService audit,
            java.time.Clock clock,
            AdminIdempotencyRecordJpaRepository idempotency) {
        this.authorization = authorization;
        this.domains = domains;
        this.entityTypes = entityTypes;
        this.relationTypes = relationTypes;
        this.releases = releases;
        this.audit = audit;
        this.clock = clock;
        this.idempotency = idempotency;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProjectService.ResearchDomainView> listDomains(UUID actorUserId) {
        authorization.requireAdministrator(actorUserId);
        Map<UUID, List<ResearchDomainEntity>> byParent =
                domains.findAll().stream()
                        .sorted(
                                Comparator.comparingInt(ResearchDomainEntity::getDisplayOrder)
                                        .thenComparing(ResearchDomainEntity::getName))
                        .collect(
                                Collectors.groupingBy(
                                        value ->
                                                value.getParentId() == null
                                                        ? ROOT
                                                        : value.getParentId(),
                                        LinkedHashMap::new,
                                        Collectors.toList()));
        return byParent.getOrDefault(ROOT, List.of()).stream()
                .map(value -> domainTree(value, byParent, 0, new HashSet<>()))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public DomainOntologyView getOntology(
            UUID actorUserId, UUID domainId, String requestedReleaseVersion) {
        authorization.requireAdministrator(actorUserId);
        if (!domains.existsById(domainId)) {
            throw notFound("Research domain was not found");
        }
        String releaseVersion =
                requestedReleaseVersion == null || requestedReleaseVersion.isBlank()
                        ? latestRelease(domainId)
                        : requestedReleaseVersion.trim();
        Optional<DomainOntologyReleaseEntity> storedRelease =
                releases == null
                        ? Optional.empty()
                        : releases.findByResearchDomainIdAndReleaseVersion(
                                domainId, releaseVersion);
        OntologyReleaseStatus releaseStatus =
                storedRelease
                        .map(DomainOntologyReleaseEntity::getStatus)
                        .orElse(OntologyReleaseStatus.PUBLISHED);
        List<DomainEntityTypeEntity> entities =
                entityTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(
                        domainId, releaseVersion);
        List<DomainRelationTypeEntity> relations =
                relationTypes.findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(
                        domainId, releaseVersion);
        if (storedRelease.isEmpty() && entities.isEmpty() && relations.isEmpty()) {
            throw notFound("Ontology release was not found");
        }
        return new DomainOntologyView(
                domainId,
                releaseVersion,
                releaseStatus,
                entities.stream().map(this::view).toList(),
                relations.stream().map(this::view).toList());
    }

    @Override
    @Transactional(readOnly = true)
    public List<DomainOntologyView> listReleases(UUID actorUserId, UUID domainId) {
        authorization.requireAdministrator(actorUserId);
        findDomain(domainId);
        return releases
                .findAllByResearchDomainIdOrderByCreatedAtDescReleaseVersionDesc(domainId)
                .stream()
                .map(release -> getOntology(actorUserId, domainId, release.getReleaseVersion()))
                .toList();
    }

    @Override
    @Transactional
    public ProjectService.ResearchDomainView createDomain(
            UUID actorUserId, DomainDraft draft, String idempotencyKey) {
        authorization.requireAdministrator(actorUserId);
        String requestHash = requestHash(draft.toString());
        AdminIdempotencyRecordEntity replay =
                findReplay(actorUserId, "DOMAIN_CREATE", idempotencyKey, requestHash);
        if (replay != null) return toView(findDomain(replay.getResourceId()));
        String code = normalize(draft.code());
        if (domains.existsByCode(code)) throw duplicate("Domain code already exists");
        validateParent(draft.parentId());
        Instant now = clock.instant();
        ResearchDomainEntity domain =
                ResearchDomainEntity.create(
                        UUID.randomUUID(),
                        draft.parentId(),
                        code,
                        normalize(draft.name()),
                        draft.description(),
                        draft.status(),
                        draft.displayOrder(),
                        now);
        domains.save(domain);
        saveIdempotency(
                actorUserId, "DOMAIN_CREATE", idempotencyKey, requestHash, domain.getId(), now);
        audit.record(
                actorUserId, null, null, "DOMAIN_CREATED", "RESEARCH_DOMAIN", domain.getId(), null);
        return toView(domain);
    }

    @Override
    @Transactional
    public ProjectService.ResearchDomainView updateDomain(
            UUID actorUserId, UUID domainId, DomainDraft draft) {
        authorization.requireAdministrator(actorUserId);
        ResearchDomainEntity domain = findDomain(domainId);
        String code = normalize(draft.code());
        if (domains.existsByCodeAndIdNot(code, domainId))
            throw duplicate("Domain code already exists");
        if (domainId.equals(draft.parentId())) throw invalid("A domain cannot be its own parent");
        validateParent(draft.parentId());
        domain.update(
                draft.parentId(),
                code,
                normalize(draft.name()),
                draft.description(),
                draft.displayOrder(),
                clock.instant());
        audit.record(actorUserId, null, null, "DOMAIN_UPDATED", "RESEARCH_DOMAIN", domainId, null);
        return toView(domain);
    }

    @Override
    @Transactional
    public ProjectService.ResearchDomainView changeDomainStatus(
            UUID actorUserId, UUID domainId, DomainStatus status) {
        authorization.requireAdministrator(actorUserId);
        ResearchDomainEntity domain = findDomain(domainId);
        if (domain.getStatus() == status) return toView(domain);
        if (domain.getStatus() == DomainStatus.DRAFT && status != DomainStatus.ACTIVE) {
            throw invalid("A draft domain must be activated before it can be deactivated");
        }
        if (status == DomainStatus.INACTIVE
                && domains.existsByParentIdAndStatus(domainId, DomainStatus.ACTIVE)) {
            throw invalid("An active domain cannot be deactivated while it has active children");
        }
        domain.changeStatus(status, clock.instant());
        audit.record(
                actorUserId,
                null,
                null,
                "DOMAIN_STATUS_CHANGED",
                "RESEARCH_DOMAIN",
                domainId,
                status.name());
        return toView(domain);
    }

    @Override
    @Transactional
    public DomainOntologyView createRelease(
            UUID actorUserId, UUID domainId, OntologyDraft draft, String idempotencyKey) {
        authorization.requireAdministrator(actorUserId);
        findDomain(domainId);
        String version = normalize(draft.releaseVersion());
        validateReleaseVersion(version);
        String requestHash = requestHash(domainId + ":" + draft);
        AdminIdempotencyRecordEntity replay =
                findReplay(actorUserId, "ONTOLOGY_RELEASE_CREATE", idempotencyKey, requestHash);
        if (replay != null) {
            DomainOntologyReleaseEntity existing =
                    releases.findById(replay.getResourceId())
                            .orElseThrow(() -> notFound("Ontology release was not found"));
            return getOntology(actorUserId, domainId, existing.getReleaseVersion());
        }
        if (releases.findByResearchDomainIdAndReleaseVersion(domainId, version).isPresent()) {
            throw duplicate("Ontology release already exists");
        }
        DomainOntologyReleaseEntity release =
                DomainOntologyReleaseEntity.draft(domainId, version, clock.instant());
        releases.save(release);
        saveIdempotency(
                actorUserId,
                "ONTOLOGY_RELEASE_CREATE",
                idempotencyKey,
                requestHash,
                release.getId(),
                clock.instant());
        replaceTypes(
                domainId, new OntologyDraft(version, draft.entityTypes(), draft.relationTypes()));
        audit.record(
                actorUserId,
                null,
                null,
                "ONTOLOGY_RELEASE_CREATED",
                "ONTOLOGY_RELEASE",
                release.getId(),
                null);
        return getOntology(actorUserId, domainId, version);
    }

    @Override
    @Transactional
    public DomainOntologyView updateDraftRelease(
            UUID actorUserId, UUID domainId, String releaseVersion, OntologyDraft draft) {
        authorization.requireAdministrator(actorUserId);
        DomainOntologyReleaseEntity release = findRelease(domainId, releaseVersion);
        if (release.getStatus() != OntologyReleaseStatus.DRAFT) {
            throw invalid("Published ontology releases are immutable");
        }
        replaceTypes(
                domainId,
                new OntologyDraft(
                        release.getReleaseVersion(), draft.entityTypes(), draft.relationTypes()));
        audit.record(
                actorUserId,
                null,
                null,
                "ONTOLOGY_RELEASE_UPDATED",
                "ONTOLOGY_RELEASE",
                release.getId(),
                null);
        return getOntology(actorUserId, domainId, release.getReleaseVersion());
    }

    @Override
    @Transactional
    public DomainOntologyView importTypes(
            UUID actorUserId,
            UUID domainId,
            String releaseVersion,
            ImportDraft draft,
            String idempotencyKey) {
        authorization.requireAdministrator(actorUserId);
        if (draft == null || draft.entityTypes() == null || draft.relationTypes() == null) {
            throw invalidImport("Both type lists are required");
        }
        int count = draft.entityTypes().size() + draft.relationTypes().size();
        if (count < 1 || count > 500) {
            throw invalidImport("Import must contain between 1 and 500 types");
        }
        for (ImportTypeDraft type : draft.entityTypes()) validateImportType(type);
        for (ImportTypeDraft type : draft.relationTypes()) validateImportType(type);
        String version = normalize(releaseVersion);
        String requestHash = requestHash(domainId + ":" + version + ":" + draft);
        AdminIdempotencyRecordEntity replay =
                findReplay(actorUserId, "ONTOLOGY_TYPES_IMPORT", idempotencyKey, requestHash);
        if (replay != null) return getOntology(actorUserId, domainId, version);
        DomainOntologyReleaseEntity release =
                releases.lockByDomainAndVersion(domainId, version)
                        .orElseThrow(() -> notFound("Ontology release was not found"));
        if (release.getStatus() != OntologyReleaseStatus.DRAFT) {
            throw invalid("Only a draft ontology release can be imported into");
        }
        Set<String> entityCodes =
                entityTypes
                        .findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, version)
                        .stream()
                        .map(value -> value.getCode().toUpperCase(Locale.ROOT))
                        .collect(Collectors.toCollection(HashSet::new));
        Set<String> relationCodes =
                relationTypes
                        .findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(domainId, version)
                        .stream()
                        .map(value -> value.getCode().toUpperCase(Locale.ROOT))
                        .collect(Collectors.toCollection(HashSet::new));
        Instant now = clock.instant();
        release.touch(now);
        releases.saveAndFlush(release);
        entityTypes.saveAll(
                draft.entityTypes().stream()
                        .map(
                                value ->
                                        DomainEntityTypeEntity.create(
                                                domainId,
                                                version,
                                                nextTypeCode(value.name(), entityCodes),
                                                value.name().trim(),
                                                value.description(),
                                                DomainStatus.ACTIVE,
                                                now))
                        .toList());
        relationTypes.saveAll(
                draft.relationTypes().stream()
                        .map(
                                value ->
                                        DomainRelationTypeEntity.create(
                                                domainId,
                                                version,
                                                nextTypeCode(value.name(), relationCodes),
                                                value.name().trim(),
                                                value.description(),
                                                DomainStatus.ACTIVE,
                                                now))
                        .toList());
        saveIdempotency(
                actorUserId,
                "ONTOLOGY_TYPES_IMPORT",
                idempotencyKey,
                requestHash,
                release.getId(),
                now);
        audit.record(
                actorUserId,
                null,
                null,
                "ONTOLOGY_TYPES_IMPORTED",
                "ONTOLOGY_RELEASE",
                release.getId(),
                null);
        return getOntology(actorUserId, domainId, version);
    }

    private void validateImportType(ImportTypeDraft type) {
        if (type == null
                || type.name() == null
                || type.name().isBlank()
                || type.name().length() > 200
                || (type.description() != null && type.description().length() > 2000)) {
            throw invalidImport(
                    "Each imported type needs a name of at most 200 characters and a description of at most 2000 characters");
        }
    }

    private ApiException invalidImport(String message) {
        return new ApiException(
                HttpStatus.UNPROCESSABLE_ENTITY, ErrorCode.VALIDATION_ERROR, message);
    }

    private String nextTypeCode(String name, Set<String> used) {
        String base =
                Normalizer.normalize(
                                name.trim().replace('đ', 'd').replace('Đ', 'D'),
                                Normalizer.Form.NFKD)
                        .replaceAll("\\p{M}", "")
                        .toUpperCase(Locale.ROOT)
                        .replaceAll("[^A-Z0-9]+", "_")
                        .replaceAll("^_+|_+$", "");
        if (base.length() > 100) base = base.substring(0, 100).replaceAll("_+$", "");
        if (base.isEmpty()) base = "TYPE";
        String code = base;
        for (int suffix = 2; used.contains(code); suffix++) {
            String ending = "_" + suffix;
            code =
                    base.substring(0, Math.min(base.length(), 100 - ending.length()))
                                    .replaceAll("_+$", "")
                            + ending;
        }
        used.add(code);
        return code;
    }

    @Override
    @Transactional
    public DomainOntologyView publishRelease(
            UUID actorUserId, UUID domainId, String releaseVersion) {
        authorization.requireAdministrator(actorUserId);
        List<DomainOntologyReleaseEntity> locked = releases.lockAllByDomain(domainId);
        DomainOntologyReleaseEntity release = findRelease(locked, releaseVersion);
        if (entityTypes
                        .findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(
                                domainId, release.getReleaseVersion())
                        .isEmpty()
                && relationTypes
                        .findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(
                                domainId, release.getReleaseVersion())
                        .isEmpty()) {
            throw invalid("An ontology release must contain at least one type");
        }
        Instant now = clock.instant();
        deactivatePublishedExcept(actorUserId, locked, release, now);
        release.publish(now);
        audit.record(
                actorUserId,
                null,
                null,
                "ONTOLOGY_RELEASE_PUBLISHED",
                "ONTOLOGY_RELEASE",
                release.getId(),
                null);
        return getOntology(actorUserId, domainId, release.getReleaseVersion());
    }

    @Override
    @Transactional
    public DomainOntologyView changeReleaseStatus(
            UUID actorUserId, UUID domainId, String releaseVersion, OntologyReleaseStatus status) {
        authorization.requireAdministrator(actorUserId);
        List<DomainOntologyReleaseEntity> locked = releases.lockAllByDomain(domainId);
        DomainOntologyReleaseEntity release = findRelease(locked, releaseVersion);
        Instant now = clock.instant();
        if (status == OntologyReleaseStatus.PUBLISHED) {
            deactivatePublishedExcept(actorUserId, locked, release, now);
        }
        release.changeStatus(status, now);
        audit.record(
                actorUserId,
                null,
                null,
                "ONTOLOGY_RELEASE_STATUS_CHANGED",
                "ONTOLOGY_RELEASE",
                release.getId(),
                status.name());
        return getOntology(actorUserId, domainId, release.getReleaseVersion());
    }

    @Override
    @Transactional
    public void deleteDraftRelease(UUID actorUserId, UUID domainId, String releaseVersion) {
        authorization.requireAdministrator(actorUserId);
        DomainOntologyReleaseEntity release = findRelease(domainId, releaseVersion);
        if (release.getStatus() != OntologyReleaseStatus.DRAFT) {
            throw invalid("Only a draft ontology release can be deleted");
        }
        entityTypes.deleteAllByResearchDomainIdAndReleaseVersion(
                domainId, release.getReleaseVersion());
        relationTypes.deleteAllByResearchDomainIdAndReleaseVersion(
                domainId, release.getReleaseVersion());
        releases.delete(release);
        audit.record(
                actorUserId,
                null,
                null,
                "ONTOLOGY_RELEASE_DELETED",
                "ONTOLOGY_RELEASE",
                release.getId(),
                null);
    }

    private void replaceTypes(UUID domainId, OntologyDraft draft) {
        entityTypes.deleteAllByResearchDomainIdAndReleaseVersion(domainId, draft.releaseVersion());
        relationTypes.deleteAllByResearchDomainIdAndReleaseVersion(
                domainId, draft.releaseVersion());
        Instant now = clock.instant();
        entityTypes.saveAll(
                draft.entityTypes().stream()
                        .map(
                                value ->
                                        DomainEntityTypeEntity.create(
                                                domainId,
                                                draft.releaseVersion(),
                                                normalize(value.code()),
                                                normalize(value.name()),
                                                value.description(),
                                                DomainStatus.ACTIVE,
                                                now))
                        .toList());
        relationTypes.saveAll(
                draft.relationTypes().stream()
                        .map(
                                value ->
                                        DomainRelationTypeEntity.create(
                                                domainId,
                                                draft.releaseVersion(),
                                                normalize(value.code()),
                                                normalize(value.name()),
                                                value.description(),
                                                DomainStatus.ACTIVE,
                                                now))
                        .toList());
    }

    private DomainOntologyReleaseEntity findRelease(UUID domainId, String releaseVersion) {
        return releases.findByResearchDomainIdAndReleaseVersion(domainId, normalize(releaseVersion))
                .orElseThrow(() -> notFound("Ontology release was not found"));
    }

    private DomainOntologyReleaseEntity findRelease(
            List<DomainOntologyReleaseEntity> releases, String releaseVersion) {
        String version = normalize(releaseVersion);
        return releases.stream()
                .filter(value -> value.getReleaseVersion().equals(version))
                .findFirst()
                .orElseThrow(() -> notFound("Ontology release was not found"));
    }

    private void deactivatePublishedExcept(
            UUID actorUserId,
            List<DomainOntologyReleaseEntity> releases,
            DomainOntologyReleaseEntity selected,
            Instant now) {
        releases.stream()
                .filter(value -> !value.getId().equals(selected.getId()))
                .filter(value -> value.getStatus() == OntologyReleaseStatus.PUBLISHED)
                .forEach(
                        value -> {
                            value.changeStatus(OntologyReleaseStatus.INACTIVE, now);
                            audit.record(
                                    actorUserId,
                                    null,
                                    null,
                                    "ONTOLOGY_RELEASE_STATUS_CHANGED",
                                    "ONTOLOGY_RELEASE",
                                    value.getId(),
                                    "INACTIVE_AUTO_SUPERSEDED");
                        });
    }

    private void validateReleaseVersion(String version) {
        if (version == null
                || !version.matches("[A-Za-z0-9_-][A-Za-z0-9._-]{0,99}")
                || version.equals(".")
                || version.equals("..")) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Release version is not a valid path segment");
        }
    }

    private ResearchDomainEntity findDomain(UUID domainId) {
        return domains.findById(domainId)
                .orElseThrow(() -> notFound("Research domain was not found"));
    }

    private void validateParent(UUID parentId) {
        if (parentId != null && !domains.existsById(parentId))
            throw notFound("Parent domain was not found");
    }

    private ProjectService.ResearchDomainView toView(ResearchDomainEntity domain) {
        return new ProjectService.ResearchDomainView(
                domain.getId(),
                domain.getParentId(),
                domain.getCode(),
                domain.getName(),
                domain.getDescription(),
                domain.getStatus(),
                domain.getDisplayOrder(),
                0,
                List.of());
    }

    private String normalize(String value) {
        return value == null ? null : value.trim();
    }

    private AdminIdempotencyRecordEntity findReplay(
            UUID actorUserId, String operation, String key, String requestHash) {
        if (idempotency == null || key == null || key.isBlank()) return null;
        return idempotency
                .findByActorUserIdAndOperationAndIdempotencyKey(actorUserId, operation, key)
                .map(
                        value -> {
                            if (!value.getRequestHash().equals(requestHash)) {
                                throw new ApiException(
                                        HttpStatus.CONFLICT,
                                        ErrorCode.IDEMPOTENCY_CONFLICT,
                                        "Idempotency-Key was reused with a different request");
                            }
                            return value;
                        })
                .orElse(null);
    }

    private void saveIdempotency(
            UUID actorUserId,
            String operation,
            String key,
            String requestHash,
            UUID resourceId,
            Instant now) {
        if (idempotency != null && key != null && !key.isBlank()) {
            idempotency.save(
                    AdminIdempotencyRecordEntity.create(
                            actorUserId, operation, key, requestHash, resourceId, now));
        }
    }

    private String requestHash(String value) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            for (byte item : digest) result.append(String.format("%02x", item));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required", exception);
        }
    }

    private ApiException duplicate(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.DUPLICATE_RESOURCE, message);
    }

    private ApiException invalid(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.INVALID_STATE_TRANSITION, message);
    }

    private String latestRelease(UUID domainId) {
        if (releases != null) {
            Optional<DomainOntologyReleaseEntity> latest =
                    releases
                            .findAllByResearchDomainIdOrderByCreatedAtDescReleaseVersionDesc(
                                    domainId)
                            .stream()
                            .findFirst();
            if (latest.isPresent()) return latest.get().getReleaseVersion();
        }
        Optional<ReleaseCandidate> entity =
                entityTypes
                        .findTopByResearchDomainIdOrderByCreatedAtDescReleaseVersionDesc(domainId)
                        .map(
                                value ->
                                        new ReleaseCandidate(
                                                value.getReleaseVersion(), value.getCreatedAt()));
        Optional<ReleaseCandidate> relation =
                relationTypes
                        .findTopByResearchDomainIdOrderByCreatedAtDescReleaseVersionDesc(domainId)
                        .map(
                                value ->
                                        new ReleaseCandidate(
                                                value.getReleaseVersion(), value.getCreatedAt()));
        return java.util.stream.Stream.of(entity, relation)
                .flatMap(Optional::stream)
                .max(
                        Comparator.comparing(ReleaseCandidate::createdAt)
                                .thenComparing(ReleaseCandidate::releaseVersion))
                .map(ReleaseCandidate::releaseVersion)
                .orElseThrow(() -> notFound("Ontology release was not found"));
    }

    private ProjectService.ResearchDomainView domainTree(
            ResearchDomainEntity domain,
            Map<UUID, List<ResearchDomainEntity>> byParent,
            int level,
            Set<UUID> ancestors) {
        if (!ancestors.add(domain.getId())) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Research domain hierarchy contains a cycle");
        }
        List<ProjectService.ResearchDomainView> children =
                byParent.getOrDefault(domain.getId(), List.of()).stream()
                        .map(
                                child ->
                                        domainTree(
                                                child,
                                                byParent,
                                                level + 1,
                                                new HashSet<>(ancestors)))
                        .toList();
        return new ProjectService.ResearchDomainView(
                domain.getId(),
                domain.getParentId(),
                domain.getCode(),
                domain.getName(),
                domain.getDescription(),
                domain.getStatus(),
                domain.getDisplayOrder(),
                level,
                children);
    }

    private OntologyTypeView view(DomainEntityTypeEntity value) {
        return new OntologyTypeView(
                value.getId(),
                value.getCode(),
                value.getName(),
                value.getDescription(),
                value.getStatus());
    }

    private OntologyTypeView view(DomainRelationTypeEntity value) {
        return new OntologyTypeView(
                value.getId(),
                value.getCode(),
                value.getName(),
                value.getDescription(),
                value.getStatus());
    }

    private ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, message);
    }

    private record ReleaseCandidate(String releaseVersion, Instant createdAt) {}
}
