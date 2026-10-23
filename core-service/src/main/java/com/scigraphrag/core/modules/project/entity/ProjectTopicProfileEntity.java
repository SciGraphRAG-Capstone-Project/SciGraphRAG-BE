package com.scigraphrag.core.modules.project.entity;

import com.fasterxml.jackson.databind.JsonNode;
import com.scigraphrag.core.modules.project.enums.TopicProfileStatus;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "project_topic_profiles")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ProjectTopicProfileEntity {
    @Id private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "version_number", nullable = false)
    private int versionNumber;

    @Column(name = "research_domain_id", nullable = false)
    private UUID researchDomainId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "domain_path_snapshot_json", nullable = false, columnDefinition = "jsonb")
    private JsonNode domainPathSnapshot;

    @Column(name = "topic_name", nullable = false, length = 300)
    private String topicName;

    @Column(name = "scope_description", nullable = false)
    private String scopeDescription;

    @Column(name = "inclusion_criteria", nullable = false)
    private String inclusionCriteria;

    @Column(name = "exclusion_criteria", nullable = false)
    private String exclusionCriteria;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "keywords_json", nullable = false, columnDefinition = "jsonb")
    private JsonNode keywords;

    @Column(name = "content_hash", nullable = false, length = 128)
    private String contentHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private TopicProfileStatus status;

    @Column(name = "authored_by_member_id")
    private UUID authoredByMemberId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "superseded_at")
    private Instant supersededAt;

    public static ProjectTopicProfileEntity create(
            UUID id,
            UUID projectId,
            int versionNumber,
            UUID researchDomainId,
            JsonNode domainPathSnapshot,
            String topicName,
            String scopeDescription,
            String inclusionCriteria,
            String exclusionCriteria,
            JsonNode keywords,
            String contentHash,
            UUID authoredByMemberId,
            Instant now) {
        return new ProjectTopicProfileEntity(
                id,
                projectId,
                versionNumber,
                researchDomainId,
                domainPathSnapshot,
                topicName,
                scopeDescription,
                inclusionCriteria,
                exclusionCriteria,
                keywords,
                contentHash,
                TopicProfileStatus.ACTIVE,
                authoredByMemberId,
                now,
                null);
    }

    public void supersede(Instant now) {
        this.status = TopicProfileStatus.SUPERSEDED;
        this.supersededAt = now;
    }
}
