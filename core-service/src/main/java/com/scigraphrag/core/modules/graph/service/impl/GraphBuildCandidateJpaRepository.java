package com.scigraphrag.core.modules.graph.service.impl;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class GraphBuildCandidateJpaRepository {
    private final EntityManager em;

    public boolean lockProject(UUID projectId) {
        return !em.createNativeQuery("SELECT id FROM projects WHERE id = :projectId FOR UPDATE")
                .setParameter("projectId", projectId)
                .getResultList()
                .isEmpty();
    }

    public Prior prior(UUID projectId, String key) {
        var rows =
                em.createNativeQuery(
                                "SELECT j.request_hash, b.id, j.id FROM ai_jobs j "
                                        + "JOIN graph_builds b ON b.ai_job_id = j.id AND b.project_id = j.project_id "
                                        + "WHERE j.project_id = :projectId AND j.idempotency_key = :key")
                        .setParameter("projectId", projectId)
                        .setParameter("key", key)
                        .getResultList();
        if (rows.isEmpty()) return null;
        Object[] row = (Object[]) rows.getFirst();
        return new Prior((String) row[0], (UUID) row[1], (UUID) row[2]);
    }

    public boolean hasCandidate(UUID projectId) {
        Number count =
                (Number)
                        em.createNativeQuery(
                                        "SELECT count(*) FROM graph_builds WHERE project_id = :projectId "
                                                + "AND status IN ('QUEUED', 'RUNNING', 'VALIDATING')")
                                .setParameter("projectId", projectId)
                                .getSingleResult();
        return count.longValue() > 0;
    }

    public int nextNumber(UUID projectId) {
        Number number =
                (Number)
                        em.createNativeQuery(
                                        "SELECT coalesce(max(build_number), 0) + 1 FROM graph_builds "
                                                + "WHERE project_id = :projectId")
                                .setParameter("projectId", projectId)
                                .getSingleResult();
        return number.intValue();
    }

    public boolean releaseMatches(UUID projectId, UUID releaseId) {
        Number count =
                (Number)
                        em.createNativeQuery(
                                        "SELECT count(*) FROM projects p JOIN domain_ontology_releases r "
                                                + "ON r.research_domain_id = p.research_domain_id "
                                                + "WHERE p.id = :projectId AND r.id = :releaseId "
                                                + "AND r.status = 'PUBLISHED'")
                                .setParameter("projectId", projectId)
                                .setParameter("releaseId", releaseId)
                                .getSingleResult();
        return count.longValue() == 1;
    }

    public UUID publishedRelease(UUID projectId) {
        var rows =
                em.createNativeQuery(
                                "SELECT r.id FROM projects p JOIN domain_ontology_releases r "
                                        + "ON r.research_domain_id=p.research_domain_id "
                                        + "WHERE p.id=:projectId AND r.status='PUBLISHED' "
                                        + "ORDER BY r.published_at DESC NULLS LAST, r.created_at DESC LIMIT 1")
                        .setParameter("projectId", projectId)
                        .getResultList();
        return rows.isEmpty() ? null : (UUID) rows.getFirst();
    }

    public OntologySnapshot ontologySnapshot(UUID projectId, UUID releaseId) {
        var releaseRows =
                em.createNativeQuery(
                                "SELECT r.release_version, r.research_domain_id FROM projects p "
                                        + "JOIN domain_ontology_releases r ON r.research_domain_id=p.research_domain_id "
                                        + "WHERE p.id=:projectId AND r.id=:releaseId AND r.status='PUBLISHED'")
                        .setParameter("projectId", projectId)
                        .setParameter("releaseId", releaseId)
                        .getResultList();
        if (releaseRows.size() != 1) return null;
        Object[] release = (Object[]) releaseRows.getFirst();
        String releaseVersion = (String) release[0];
        UUID domainId = (UUID) release[1];
        List<OntologyTerm> domains =
                terms(
                        em.createNativeQuery(
                                        "WITH RECURSIVE domain_path AS ("
                                                + "SELECT d.id,d.parent_id,d.code,d.name,d.description,0 AS depth "
                                                + "FROM research_domains d WHERE d.id=:domainId UNION ALL "
                                                + "SELECT parent.id,parent.parent_id,parent.code,parent.name,parent.description,"
                                                + "child.depth+1 FROM research_domains parent JOIN domain_path child "
                                                + "ON child.parent_id=parent.id) SELECT code,name,description "
                                                + "FROM domain_path ORDER BY depth DESC")
                                .setParameter("domainId", domainId)
                                .getResultList());
        List<OntologyTerm> entityTypes =
                terms(
                        em.createNativeQuery(
                                        "SELECT code,name,description FROM domain_entity_types "
                                                + "WHERE research_domain_id=:domainId AND release_version=:version "
                                                + "AND status='ACTIVE' ORDER BY code")
                                .setParameter("domainId", domainId)
                                .setParameter("version", releaseVersion)
                                .getResultList());
        List<OntologyTerm> relationTypes =
                terms(
                        em.createNativeQuery(
                                        "SELECT code,name,description FROM domain_relation_types "
                                                + "WHERE research_domain_id=:domainId AND release_version=:version "
                                                + "AND status='ACTIVE' ORDER BY code")
                                .setParameter("domainId", domainId)
                                .setParameter("version", releaseVersion)
                                .getResultList());
        return new OntologySnapshot(releaseVersion, domains, entityTypes, relationTypes);
    }

    private static List<OntologyTerm> terms(List<?> rows) {
        List<OntologyTerm> result = new ArrayList<>();
        for (Object item : rows) {
            Object[] row = (Object[]) item;
            result.add(
                    new OntologyTerm(
                            (String) row[0],
                            (String) row[1],
                            row[2] == null ? null : (String) row[2]));
        }
        return List.copyOf(result);
    }

    public com.scigraphrag.core.modules.graph.service.CreateGraphBuildService.Job job(
            UUID projectId, UUID jobId, UUID buildId) {
        Object[] row =
                (Object[])
                        em.createNativeQuery(
                                        "SELECT id, project_id, requested_by_member_id, job_type, "
                                                + "correlation_id, status, failure_code, created_at, completed_at "
                                                + "FROM ai_jobs WHERE project_id=:projectId AND id=:jobId")
                                .setParameter("projectId", projectId)
                                .setParameter("jobId", jobId)
                                .getSingleResult();
        return new com.scigraphrag.core.modules.graph.service.CreateGraphBuildService.Job(
                (UUID) row[0],
                (UUID) row[1],
                (UUID) row[2],
                (String) row[3],
                "GRAPH_BUILD",
                buildId.toString(),
                (UUID) row[4],
                (String) row[5],
                (String) row[6],
                toInstant(row[7]),
                null,
                row[8] == null ? null : toInstant(row[8]));
    }

    private static Instant toInstant(Object value) {
        return value instanceof Instant instant ? instant : ((OffsetDateTime) value).toInstant();
    }

    public void insertJob(
            UUID jobId,
            UUID projectId,
            UUID memberId,
            String mode,
            UUID correlationId,
            String key,
            String requestHash,
            Instant now) {
        em.createNativeQuery(
                        "INSERT INTO ai_jobs (id, project_id, requested_by_member_id, "
                                + "job_type, correlation_id, idempotency_key, request_hash, status, "
                                + "created_at, updated_at) VALUES (:id, :projectId, :memberId, :type, "
                                + ":correlationId, :key, :hash, 'QUEUED', :now, :now)")
                .setParameter("id", jobId)
                .setParameter("projectId", projectId)
                .setParameter("memberId", memberId)
                .setParameter("type", mode + "_GRAPH")
                .setParameter("correlationId", correlationId)
                .setParameter("key", key)
                .setParameter("hash", requestHash)
                .setParameter("now", now)
                .executeUpdate();
    }

    public void insertBuild(
            UUID buildId,
            UUID projectId,
            UUID jobId,
            int number,
            String mode,
            String papersJson,
            String manifestKey,
            String manifestHash,
            UUID releaseId,
            String pipelineConfigId,
            Instant now) {
        em.createNativeQuery(
                        "INSERT INTO graph_builds (id, project_id, ai_job_id, build_number, "
                                + "build_mode, paper_manifest_json, manifest_object_key, manifest_hash, "
                                + "ontology_release_id, pipeline_config_id, status, active, created_at) "
                                + "VALUES (:id, :projectId, :jobId, :number, :mode, cast(:papers AS jsonb), "
                                + ":manifestKey, :manifestHash, :releaseId, :configId, 'QUEUED', false, :now)")
                .setParameter("id", buildId)
                .setParameter("projectId", projectId)
                .setParameter("jobId", jobId)
                .setParameter("number", number)
                .setParameter("mode", mode)
                .setParameter("papers", papersJson)
                .setParameter("manifestKey", manifestKey)
                .setParameter("manifestHash", manifestHash)
                .setParameter("releaseId", releaseId)
                .setParameter("configId", pipelineConfigId)
                .setParameter("now", now)
                .executeUpdate();
        em.createNativeQuery(
                        "INSERT INTO graph_build_status_history "
                                + "(id,project_id,graph_build_id,status,entered_at) "
                                + "VALUES (:id,:projectId,:buildId,'QUEUED',:now)")
                .setParameter("id", UUID.randomUUID())
                .setParameter("projectId", projectId)
                .setParameter("buildId", buildId)
                .setParameter("now", now)
                .executeUpdate();
    }

    public void appendOutbox(UUID eventId, UUID buildId, String type, String payload, Instant now) {
        em.createNativeQuery(
                        "INSERT INTO outbox_events (id, event_id, aggregate_id, event_type, "
                                + "schema_version, payload_json, status, created_at) VALUES (:id, :eventId, "
                                + ":buildId, :type, 1, cast(:payload AS jsonb), 'PENDING', :now)")
                .setParameter("id", UUID.randomUUID())
                .setParameter("eventId", eventId)
                .setParameter("buildId", buildId)
                .setParameter("type", type)
                .setParameter("payload", payload)
                .setParameter("now", now)
                .executeUpdate();
    }

    public void audit(
            UUID projectId,
            UUID actorId,
            UUID memberId,
            UUID buildId,
            UUID correlationId,
            Instant now) {
        em.createNativeQuery(
                        "INSERT INTO audit_events (id, actor_user_id, actor_member_id, "
                                + "project_id, action, target_type, target_id, correlation_id, created_at) "
                                + "VALUES (:id, :actorId, :memberId, :projectId, 'GRAPH_BUILD_REQUESTED', "
                                + "'GRAPH_BUILD', :buildId, :correlationId, :now)")
                .setParameter("id", UUID.randomUUID())
                .setParameter("actorId", actorId)
                .setParameter("memberId", memberId)
                .setParameter("projectId", projectId)
                .setParameter("buildId", buildId)
                .setParameter("correlationId", correlationId)
                .setParameter("now", now)
                .executeUpdate();
    }

    public record Prior(String requestHash, UUID buildId, UUID jobId) {}

    public record OntologyTerm(String code, String name, String description) {}

    public record OntologySnapshot(
            String releaseVersion,
            List<OntologyTerm> domainPath,
            List<OntologyTerm> entityTypes,
            List<OntologyTerm> relationTypes) {}
}
