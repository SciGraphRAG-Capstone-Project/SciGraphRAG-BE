package com.scigraphrag.core.modules.paper.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "project_papers")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ProjectPaperEntity {
    @Id private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "paper_id", nullable = false)
    private UUID paperId;

    @Column(name = "source_id", nullable = false)
    private UUID sourceId;

    @Column(nullable = false)
    private boolean linked;

    @Column(nullable = false)
    private String status;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "warning_summary")
    private Map<String, Object> warningSummary;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "unlinked_at")
    private Instant unlinkedAt;

    public void unlink(Instant at) {
        linked = false;
        unlinkedAt = at;
    }
}
