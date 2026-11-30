package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.modules.graph.service.impl.CurationActionJpaRepository;
import com.scigraphrag.core.modules.graph.service.impl.ResearchFindingJpaRepository;
import com.scigraphrag.core.modules.graph.service.impl.ResearchResultJpaRepository;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(properties = "core.paper.batch-poll-interval-ms=3600000")
@ActiveProfiles("test")
class GraphResearchPersistenceIT {
    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private ResearchResultJpaRepository results;
    @Autowired private CurationActionJpaRepository curations;
    @Autowired private ResearchFindingJpaRepository findings;

    private UUID projectId;
    private UUID memberId;
    private UUID buildId;
    private Instant now;

    @BeforeEach
    void seedActiveBuild() {
        jdbc.execute(
                "TRUNCATE TABLE users, research_domains, domain_ontology_releases, projects, "
                        + "project_members, ai_jobs, graph_builds, research_result_snapshots, "
                        + "curation_actions, research_findings, audit_events CASCADE");
        UUID userId = UUID.randomUUID();
        UUID domainId = UUID.randomUUID();
        UUID releaseId = UUID.randomUUID();
        UUID jobId = UUID.randomUUID();
        projectId = UUID.randomUUID();
        memberId = UUID.randomUUID();
        buildId = UUID.randomUUID();
        now = Instant.parse("2026-11-27T00:00:00Z");
        OffsetDateTime timestamp = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);

        jdbc.update(
                "INSERT INTO users(id,normalized_email,display_name,system_role,status,created_at,updated_at) "
                        + "VALUES (?,?,'Researcher','RESEARCHER','ACTIVE',?,?)",
                userId,
                userId + "@example.test",
                timestamp,
                timestamp);
        jdbc.update(
                "INSERT INTO research_domains(id,code,name,status,created_at,updated_at) "
                        + "VALUES (?,?,'Domain','ACTIVE',?,?)",
                domainId,
                "domain-" + domainId,
                timestamp,
                timestamp);
        jdbc.update(
                "INSERT INTO domain_ontology_releases(id,research_domain_id,release_version,status,"
                        + "created_at,updated_at,published_at) VALUES (?,?,'v1','PUBLISHED',?,?,?)",
                releaseId,
                domainId,
                timestamp,
                timestamp,
                timestamp);
        jdbc.update(
                "INSERT INTO projects(id,name,research_domain_id,status,created_by_user_id,created_at,updated_at) "
                        + "VALUES (?,'Project',?,'ACTIVE',?,?,?)",
                projectId,
                domainId,
                userId,
                timestamp,
                timestamp);
        jdbc.update(
                "INSERT INTO project_members(id,project_id,user_id,role,status,joined_at) "
                        + "VALUES (?,?,?,'OWNER','ACTIVE',?)",
                memberId,
                projectId,
                userId,
                timestamp);
        jdbc.update(
                "INSERT INTO ai_jobs(id,project_id,requested_by_member_id,job_type,correlation_id,"
                        + "idempotency_key,request_hash,status,created_at,updated_at,completed_at) "
                        + "VALUES (?,?,?,'BUILD_GRAPH',?,'build-key',?,'SUCCEEDED',?,?,?)",
                jobId,
                projectId,
                memberId,
                UUID.randomUUID(),
                "a".repeat(64),
                timestamp,
                timestamp,
                timestamp);
        jdbc.update(
                "INSERT INTO graph_builds(id,project_id,ai_job_id,build_number,build_mode,"
                        + "paper_manifest_json,manifest_object_key,manifest_hash,ontology_release_id,"
                        + "pipeline_config_id,graph_schema_version,status,active,created_at,activated_at,"
                        + "completed_at) VALUES (?,?,?,1,'BUILD','[{}]'::jsonb,'manifest.json',?,?,"
                        + "'research-v1','v1','ACTIVE',true,?,?,?)",
                buildId,
                projectId,
                jobId,
                "b".repeat(64),
                releaseId,
                timestamp,
                timestamp,
                timestamp);
    }

    @Test
    void persistsIdempotentResultsCurationsAndImmutableFindings() {
        UUID resultId = UUID.randomUUID();
        String requestHash = "c".repeat(64);
        var first =
                results.reserve(
                        resultId,
                        projectId,
                        buildId,
                        memberId,
                        "SCIENTIFIC_QA",
                        "qa-key",
                        requestHash,
                        now,
                        now.plusSeconds(300));
        assertThat(first.executeProvider()).isTrue();
        assertThat(first.snapshot().status()).isEqualTo("PENDING");
        assertThat(
                        results.reserve(
                                        UUID.randomUUID(),
                                        projectId,
                                        buildId,
                                        memberId,
                                        "SCIENTIFIC_QA",
                                        "qa-key",
                                        requestHash,
                                        now,
                                        now.plusSeconds(300))
                                .executeProvider())
                .isFalse();

        results.fail(resultId, "TEMPORARY_PROVIDER_FAILURE", now.plusSeconds(1));
        var retry =
                results.reserve(
                        UUID.randomUUID(),
                        projectId,
                        buildId,
                        memberId,
                        "SCIENTIFIC_QA",
                        "qa-key",
                        requestHash,
                        now.plusSeconds(2),
                        now.plusSeconds(302));
        assertThat(retry.executeProvider()).isTrue();
        assertThat(retry.snapshot().id()).isEqualTo(resultId);
        var completed =
                results.complete(
                        resultId, "{\"answer\":\"supported\"}", "d".repeat(64), now.plusSeconds(3));
        assertThat(completed.payload()).contains("supported");
        assertThat(results.completed(projectId, resultId, "SCIENTIFIC_QA").payloadHash())
                .isEqualTo("d".repeat(64));
        assertThat(results.completed(projectId, resultId, "HIDDEN_PATH")).isNull();
        assertThatThrownBy(
                        () ->
                                results.complete(
                                        resultId,
                                        "{\"answer\":\"again\"}",
                                        "e".repeat(64),
                                        now.plusSeconds(4)))
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("Research result reservation was lost");

        UUID actionId = UUID.randomUUID();
        var action =
                curations.reserve(
                        actionId,
                        projectId,
                        buildId,
                        memberId,
                        "DELETE_EXISTING_ENTITY",
                        UUID.randomUUID(),
                        null,
                        "duplicate entity",
                        "curation-key",
                        "e".repeat(64),
                        UUID.randomUUID(),
                        now);
        assertThat(action.executeProvider()).isTrue();
        curations.finish(actionId, "FAILED_APPLICATION", now.plusSeconds(1));
        assertThat(
                        curations
                                .reserve(
                                        UUID.randomUUID(),
                                        projectId,
                                        buildId,
                                        memberId,
                                        "DELETE_EXISTING_ENTITY",
                                        UUID.randomUUID(),
                                        null,
                                        "duplicate entity",
                                        "curation-key",
                                        "e".repeat(64),
                                        UUID.randomUUID(),
                                        now.plusSeconds(2))
                                .executeProvider())
                .isTrue();
        curations.finish(actionId, "APPLIED", now.plusSeconds(3));
        assertThat(
                        curations
                                .reserve(
                                        UUID.randomUUID(),
                                        projectId,
                                        buildId,
                                        memberId,
                                        "DELETE_EXISTING_ENTITY",
                                        UUID.randomUUID(),
                                        null,
                                        "duplicate entity",
                                        "curation-key",
                                        "e".repeat(64),
                                        UUID.randomUUID(),
                                        now.plusSeconds(4))
                                .executeProvider())
                .isFalse();

        UUID findingId = UUID.randomUUID();
        var finding =
                findings.save(
                        findingId,
                        projectId,
                        buildId,
                        memberId,
                        resultId,
                        "SCIENTIFIC_QA",
                        "Saved answer",
                        "{\"answer\":\"supported\"}",
                        "f".repeat(64),
                        "FULL_RESULT",
                        "finding-key",
                        "1".repeat(64),
                        UUID.randomUUID(),
                        now.plusSeconds(5));
        assertThat(finding.id()).isEqualTo(findingId);
        assertThat(
                        findings.save(
                                        UUID.randomUUID(),
                                        projectId,
                                        buildId,
                                        memberId,
                                        resultId,
                                        "SCIENTIFIC_QA",
                                        "Ignored duplicate",
                                        "{\"answer\":\"ignored\"}",
                                        "2".repeat(64),
                                        "FULL_RESULT",
                                        "different-key",
                                        "3".repeat(64),
                                        UUID.randomUUID(),
                                        now.plusSeconds(6))
                                .id())
                .isEqualTo(findingId);
        assertThat(findings.get(projectId, findingId)).isNotNull();
        assertThat(findings.get(UUID.randomUUID(), findingId)).isNull();
        assertThat(findings.list(projectId, 0, 10)).extracting("id").containsExactly(findingId);
        assertThat(findings.count(projectId)).isEqualTo(1);
        findings.updateValidity(
                projectId,
                findingId,
                "UNABLE_TO_VERIFY",
                now.plusSeconds(7),
                "provider unavailable");
        assertThat(findings.get(projectId, findingId).currentValidity())
                .isEqualTo("UNABLE_TO_VERIFY");
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "UPDATE research_findings SET title='mutated' WHERE id=?",
                                        findingId))
                .rootCause()
                .hasMessageContaining("research finding snapshot is immutable");
    }
}
