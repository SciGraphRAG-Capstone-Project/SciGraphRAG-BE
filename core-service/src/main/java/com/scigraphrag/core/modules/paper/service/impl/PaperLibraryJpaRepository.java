package com.scigraphrag.core.modules.paper.service.impl;

import com.scigraphrag.core.modules.paper.repository.PaperLibraryRepository;
import com.scigraphrag.core.modules.paper.service.PaperLibraryService;
import jakarta.persistence.EntityManager;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class PaperLibraryJpaRepository implements PaperLibraryRepository {
    private static final String FROM =
            """
            from ProjectPaperEntity l, PaperEntity p, PaperSourceEntity s
            where l.projectId=:projectId and l.linked=true
              and p.id=l.paperId and p.projectId=l.projectId
              and s.id=l.sourceId and s.projectId=l.projectId
            """;
    private final EntityManager em;

    @Override
    public long count(UUID projectId, PaperLibraryService.Filter filter) {
        var selection = selection(projectId, filter);
        var query = em.createQuery("select count(l) " + FROM + selection.jpql(), Long.class);
        selection.params().forEach(query::setParameter);
        return query.getSingleResult();
    }

    @Override
    public List<Object[]> list(
            UUID projectId, int page, int size, PaperLibraryService.Filter filter) {
        var selection = selection(projectId, filter);
        String direction = "ASC".equals(filter.sortDirection()) ? "asc" : "desc";
        var query =
                em.createQuery(
                        "select l,p,s "
                                + FROM
                                + selection.jpql()
                                + " order by "
                                + sortColumn(filter.sortBy())
                                + " "
                                + direction
                                + ", l.id desc",
                        Object[].class);
        selection.params().forEach(query::setParameter);
        return query.setFirstResult(Math.multiplyExact(page, size))
                .setMaxResults(size)
                .getResultList();
    }

    @Override
    public Object[] find(UUID projectId, UUID paperId) {
        return em.createQuery("select l,p,s " + FROM + " and l.paperId=:paperId", Object[].class)
                .setParameter("projectId", projectId)
                .setParameter("paperId", paperId)
                .getResultStream()
                .findFirst()
                .orElse(null);
    }

    @Override
    public boolean unlink(UUID projectId, UUID paperId) {
        return em.createQuery(
                                "update ProjectPaperEntity l set l.linked=false, "
                                        + "l.unlinkedAt=current_timestamp where l.projectId=:projectId "
                                        + "and l.paperId=:paperId and l.linked=true")
                        .setParameter("projectId", projectId)
                        .setParameter("paperId", paperId)
                        .executeUpdate()
                == 1;
    }

    private static Selection selection(UUID projectId, PaperLibraryService.Filter filter) {
        StringBuilder jpql = new StringBuilder();
        Map<String, Object> params = new HashMap<>();
        params.put("projectId", projectId);
        if (filter.query() != null && !filter.query().isBlank()) {
            jpql.append(" and (lower(p.canonicalTitle) like :text escape '!' ")
                    .append("or lower(p.normalizedDoi) like :text escape '!' ")
                    .append("or lower(p.normalizedArxivId) like :text escape '!' ")
                    .append("or lower(p.normalizedProviderId) like :text escape '!')");
            params.put(
                    "text",
                    "%"
                            + filter.query()
                                    .trim()
                                    .toLowerCase(java.util.Locale.ROOT)
                                    .replace("!", "!!")
                                    .replace("%", "!%")
                                    .replace("_", "!_")
                            + "%");
        }
        if (filter.publicationYear() != null) {
            jpql.append(" and p.publicationYear=:year");
            params.put("year", filter.publicationYear());
        }
        if (filter.source() != null) {
            jpql.append(
                    "UPLOAD".equals(filter.source())
                            ? " and s.method='UPLOAD_PDF'"
                            : " and s.method in ('DOI','ARXIV_ID','SEARCH_CANDIDATE')");
        }
        if (filter.status() != null) {
            jpql.append(" and l.status=:status");
            params.put("status", filter.status());
        }
        if (filter.hasWarning() != null) {
            jpql.append(
                    filter.hasWarning()
                            ? " and l.warningSummary is not null"
                            : " and l.warningSummary is null");
        }
        return new Selection(jpql.toString(), params);
    }

    private static String sortColumn(String sortBy) {
        return switch (sortBy == null ? "ADDED_AT" : sortBy) {
            case "TITLE" -> "p.canonicalTitle";
            case "PUBLICATION_YEAR" -> "p.publicationYear";
            case "SOURCE" ->
                    "case when s.method='UPLOAD_PDF' then 'UPLOAD' else 'SEMANTIC_SCHOLAR' end";
            case "STATUS" -> "l.status";
            default -> "l.createdAt";
        };
    }

    private record Selection(String jpql, Map<String, Object> params) {}
}
