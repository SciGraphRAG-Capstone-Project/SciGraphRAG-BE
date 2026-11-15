package com.scigraphrag.core.modules.project.entity;

import com.scigraphrag.core.modules.project.enums.DomainStatus;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "domain_relation_types")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DomainRelationTypeEntity {
    @Id private UUID id;

    @Column(name = "research_domain_id", nullable = false)
    private UUID researchDomainId;

    @Column(name = "release_version", nullable = false, length = 100)
    private String releaseVersion;

    @Column(nullable = false, length = 100)
    private String code;

    @Column(nullable = false, length = 200)
    private String name;

    private String description;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private DomainStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public static DomainRelationTypeEntity create(
            UUID domainId,
            String releaseVersion,
            String code,
            String name,
            String description,
            DomainStatus status,
            Instant now) {
        DomainRelationTypeEntity value = new DomainRelationTypeEntity();
        value.id = UUID.randomUUID();
        value.researchDomainId = domainId;
        value.releaseVersion = releaseVersion;
        value.code = code;
        value.name = name;
        value.description = description;
        value.status = status;
        value.createdAt = now;
        return value;
    }
}
