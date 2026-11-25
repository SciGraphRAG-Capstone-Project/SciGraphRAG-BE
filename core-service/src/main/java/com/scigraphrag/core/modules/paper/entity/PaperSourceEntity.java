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
@Table(name = "paper_sources")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PaperSourceEntity {
    @Id private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "paper_id", nullable = false)
    private UUID paperId;

    @Column(name = "ingestion_run_id", nullable = false)
    private UUID ingestionRunId;

    @Column(nullable = false)
    private String method;

    @Column(name = "metadata_source", nullable = false)
    private String metadataSource;

    @Column(name = "full_text_source", nullable = false)
    private String fullTextSource;

    @Column(name = "source_version")
    private String sourceVersion;

    @Column(name = "retrieved_at", nullable = false)
    private Instant retrievedAt;

    @Column(name = "final_object_key", nullable = false)
    private String finalObjectKey;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 64)
    private String sha256;

    @Column(name = "access_level", nullable = false)
    private String accessLevel;

    @Column(name = "rights_basis", nullable = false)
    private String rightsBasis;

    @Column(name = "license_id")
    private String licenseId;

    @Column(name = "license_url")
    private String licenseUrl;

    @Column(name = "provider_policy_version")
    private String providerPolicyVersion;

    @Column(name = "terms_checked_at", nullable = false)
    private Instant termsCheckedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "validation_summary", nullable = false)
    private Map<String, Object> validationSummary;
}
