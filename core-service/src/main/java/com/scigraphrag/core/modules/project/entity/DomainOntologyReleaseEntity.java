package com.scigraphrag.core.modules.project.entity;

import com.scigraphrag.core.modules.project.enums.OntologyReleaseStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "domain_ontology_releases")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DomainOntologyReleaseEntity {
    @Id private UUID id;

    @Column(name = "research_domain_id", nullable = false)
    private UUID researchDomainId;

    @Column(name = "release_version", nullable = false, length = 100)
    private String releaseVersion;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private OntologyReleaseStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Version
    @Column(name = "lock_version", nullable = false)
    private long lockVersion;

    public static DomainOntologyReleaseEntity draft(
            UUID domainId, String releaseVersion, Instant now) {
        DomainOntologyReleaseEntity value = new DomainOntologyReleaseEntity();
        value.id = UUID.randomUUID();
        value.researchDomainId = domainId;
        value.releaseVersion = releaseVersion;
        value.status = OntologyReleaseStatus.DRAFT;
        value.createdAt = now;
        value.updatedAt = now;
        value.lockVersion = 0;
        return value;
    }

    public void publish(Instant now) {
        if (status != OntologyReleaseStatus.DRAFT) {
            throw new IllegalStateException("Only a draft ontology release can be published");
        }
        status = OntologyReleaseStatus.PUBLISHED;
        publishedAt = now;
        updatedAt = now;
    }

    public void touch(Instant now) {
        if (status != OntologyReleaseStatus.DRAFT) {
            throw new IllegalStateException("Only a draft ontology release can be changed");
        }
        updatedAt = now.isAfter(updatedAt) ? now : updatedAt.plusMillis(1);
    }

    public void changeStatus(OntologyReleaseStatus nextStatus, Instant now) {
        if (nextStatus == OntologyReleaseStatus.DRAFT && status != OntologyReleaseStatus.DRAFT) {
            throw new IllegalStateException("Published ontology releases cannot return to draft");
        }
        if (nextStatus == OntologyReleaseStatus.PUBLISHED) {
            if (status == OntologyReleaseStatus.DRAFT) {
                publish(now);
            } else if (status == OntologyReleaseStatus.INACTIVE) {
                status = OntologyReleaseStatus.PUBLISHED;
                updatedAt = now;
            }
            return;
        }
        if (nextStatus == OntologyReleaseStatus.INACTIVE && status == OntologyReleaseStatus.DRAFT) {
            throw new IllegalStateException("A draft ontology release cannot be deactivated");
        }
        status = nextStatus;
        updatedAt = now;
    }
}
