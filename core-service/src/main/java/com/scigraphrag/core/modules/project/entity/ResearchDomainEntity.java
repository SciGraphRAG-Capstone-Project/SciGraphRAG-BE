package com.scigraphrag.core.modules.project.entity;

import com.scigraphrag.core.modules.project.enums.DomainStatus;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "research_domains")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ResearchDomainEntity {
    @Id private UUID id;

    @Column(name = "parent_id")
    private UUID parentId;

    @Column(nullable = false, unique = true, length = 100)
    private String code;

    @Column(nullable = false, length = 200)
    private String name;

    private String description;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private DomainStatus status;

    @Column(name = "display_order", nullable = false)
    private int displayOrder;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "lock_version", nullable = false)
    private long lockVersion;

    public static ResearchDomainEntity create(
            UUID id,
            UUID parentId,
            String code,
            String name,
            String description,
            DomainStatus status,
            int displayOrder,
            Instant now) {
        ResearchDomainEntity value = new ResearchDomainEntity();
        value.id = id;
        value.parentId = parentId;
        value.code = code;
        value.name = name;
        value.description = description;
        value.status = status;
        value.displayOrder = displayOrder;
        value.createdAt = now;
        value.updatedAt = now;
        value.lockVersion = 0;
        return value;
    }

    public void update(
            UUID nextParentId,
            String nextCode,
            String nextName,
            String nextDescription,
            int nextDisplayOrder,
            Instant now) {
        parentId = nextParentId;
        code = nextCode;
        name = nextName;
        description = nextDescription;
        displayOrder = nextDisplayOrder;
        updatedAt = now;
    }

    public void changeStatus(DomainStatus nextStatus, Instant now) {
        status = nextStatus;
        updatedAt = now;
    }
}
