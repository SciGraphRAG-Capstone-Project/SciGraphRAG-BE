package com.scigraphrag.core.modules.project.entity;

import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "projects")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ProjectEntity {
    @Id private UUID id;

    @Column(nullable = false, length = 200)
    private String name;

    private String description;

    @Column(name = "research_domain_id")
    private UUID researchDomainId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ProjectStatus status;

    @Column(name = "created_by_user_id", nullable = false)
    private UUID createdByUserId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static ProjectEntity create(
            UUID id, String name, String description, UUID createdByUserId, Instant now) {
        return new ProjectEntity(
                id, name, description, null, ProjectStatus.DRAFT, createdByUserId, now, now);
    }

    public void updateSettings(
            String name,
            String description,
            UUID researchDomainId,
            boolean updateDomain,
            Instant now) {
        if (name != null) this.name = name;
        if (description != null) this.description = description;
        if (updateDomain) this.researchDomainId = researchDomainId;
        this.updatedAt = now;
    }

    public void archive(Instant now) {
        this.status = ProjectStatus.ARCHIVED;
        this.updatedAt = now;
    }
}
