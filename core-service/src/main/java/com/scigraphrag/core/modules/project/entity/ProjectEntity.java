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

    @Column(name = "active_topic_profile_id")
    private UUID activeTopicProfileId;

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
                id, name, description, null, ProjectStatus.ACTIVE, createdByUserId, now, now);
    }

    public void activateProfile(UUID profileId, Instant now) {
        this.activeTopicProfileId = profileId;
        this.updatedAt = now;
    }

    public void updateMetadata(String name, String description, Instant now) {
        if (name != null) this.name = name;
        if (description != null) this.description = description;
        this.updatedAt = now;
    }

    public void archive(Instant now) {
        this.status = ProjectStatus.ARCHIVED;
        this.updatedAt = now;
    }
}
