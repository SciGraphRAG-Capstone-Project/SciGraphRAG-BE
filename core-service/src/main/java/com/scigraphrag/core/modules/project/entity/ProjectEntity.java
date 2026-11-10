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

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "purge_after")
    private Instant purgeAfter;

    @Enumerated(EnumType.STRING)
    @Column(name = "pre_delete_status", length = 32)
    private ProjectStatus preDeleteStatus;

    public static ProjectEntity create(
            UUID id, String name, String description, UUID createdByUserId, Instant now) {
        return new ProjectEntity(
                id,
                name,
                description,
                null,
                ProjectStatus.DRAFT,
                createdByUserId,
                now,
                now,
                null,
                null,
                null);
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
        if (status != ProjectStatus.ACTIVE) {
            throw new IllegalStateException("Only an active Project can be archived");
        }
        this.status = ProjectStatus.ARCHIVED;
        this.updatedAt = now;
    }

    public void activate(Instant now) {
        if (status != ProjectStatus.DRAFT || researchDomainId == null) {
            throw new IllegalStateException("Project is not ready for activation");
        }
        this.status = ProjectStatus.ACTIVE;
        this.updatedAt = now;
    }

    public void unarchive(Instant now) {
        if (status != ProjectStatus.ARCHIVED) {
            throw new IllegalStateException("Only an archived Project can be unarchived");
        }
        this.status = ProjectStatus.ACTIVE;
        this.updatedAt = now;
    }

    public void moveToRecycleBin(Instant now) {
        if (status != ProjectStatus.DRAFT
                && status != ProjectStatus.ACTIVE
                && status != ProjectStatus.ARCHIVED) {
            throw new IllegalStateException("Project cannot enter the Recycle Bin");
        }
        this.preDeleteStatus = status;
        this.status = ProjectStatus.RECYCLE_BIN;
        this.deletedAt = now;
        this.purgeAfter = now.plus(java.time.Duration.ofDays(30));
        this.updatedAt = now;
    }

    public void markPurged(Instant now) {
        if (status != ProjectStatus.RECYCLE_BIN) {
            throw new IllegalStateException("Only a recycled Project can be permanently deleted");
        }
        this.status = ProjectStatus.PURGED;
        this.updatedAt = now;
    }

    public void restore(Instant now) {
        if (status != ProjectStatus.RECYCLE_BIN
                || purgeAfter == null
                || !now.isBefore(purgeAfter)
                || preDeleteStatus == null) {
            throw new IllegalStateException("Project cannot be restored");
        }
        this.status = preDeleteStatus;
        this.deletedAt = null;
        this.purgeAfter = null;
        this.preDeleteStatus = null;
        this.updatedAt = now;
    }
}
