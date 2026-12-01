package com.scigraphrag.core.modules.paper.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "papers")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PaperEntity {
    @Id private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "canonical_title", nullable = false)
    private String canonicalTitle;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "content_sha256", nullable = false, length = 64)
    private String contentSha256;

    @Column(name = "normalized_doi")
    private String normalizedDoi;

    @Column(name = "normalized_arxiv_id")
    private String normalizedArxivId;

    private String provider;

    @Column(name = "normalized_provider_id")
    private String normalizedProviderId;

    @Column(name = "publication_year")
    private Integer publicationYear;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "authors_json")
    private List<String> authors;

    private String venue;

    @Column(name = "abstract_text")
    private String abstractText;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "metadata_snapshot", nullable = false)
    private Map<String, String> metadataSnapshot;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public static PaperEntity create(
            UUID id,
            UUID projectId,
            String title,
            String hash,
            String doi,
            String arxiv,
            String provider,
            String providerId,
            Map<String, String> metadataSnapshot,
            Integer publicationYear,
            List<String> authors,
            String venue,
            String abstractText,
            Instant now) {
        PaperEntity paper = new PaperEntity();
        paper.id = id;
        paper.projectId = projectId;
        paper.canonicalTitle = title;
        paper.contentSha256 = hash;
        paper.normalizedDoi = doi;
        paper.normalizedArxivId = arxiv;
        paper.provider = provider;
        paper.normalizedProviderId = providerId;
        paper.publicationYear = publicationYear;
        paper.authors = authors == null ? null : List.copyOf(authors);
        paper.venue = venue;
        paper.abstractText = abstractText;
        paper.metadataSnapshot = Map.copyOf(metadataSnapshot);
        paper.createdAt = now;
        return paper;
    }

    public void enrichMissingMetadata(
            String doi,
            String arxiv,
            String provider,
            String providerId,
            Integer year,
            List<String> newAuthors,
            String newVenue,
            String newAbstract,
            Map<String, String> snapshot) {
        if (normalizedDoi == null) normalizedDoi = doi;
        if (normalizedArxivId == null) normalizedArxivId = arxiv;
        if (this.provider == null && normalizedProviderId == null) {
            this.provider = provider;
            normalizedProviderId = providerId;
        }
        if (publicationYear == null) publicationYear = year;
        if ((authors == null || authors.isEmpty()) && newAuthors != null && !newAuthors.isEmpty())
            authors = List.copyOf(newAuthors);
        if (venue == null) venue = newVenue;
        if (abstractText == null) abstractText = newAbstract;
        var merged = new LinkedHashMap<>(metadataSnapshot);
        snapshot.forEach(merged::putIfAbsent);
        metadataSnapshot = Map.copyOf(merged);
    }
}
