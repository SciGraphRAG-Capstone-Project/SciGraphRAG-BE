package com.scigraphrag.core.modules.paper.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.scigraphrag.core.modules.paper.entity.PaperSourceEntity;
import com.scigraphrag.core.modules.paper.repository.PaperLibraryRepository;
import jakarta.persistence.EntityManager;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(properties = "core.paper.batch-poll-interval-ms=3600000")
@ActiveProfiles("test")
@Transactional
class PaperLibraryJpaRepositoryIT {
    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private EntityManager em;
    @Autowired private PaperLibraryRepository library;

    @Test
    void listsOnlyLinkedProjectOccurrenceAndPreservesSourceAfterUnlink() {
        UUID actor = UUID.randomUUID();
        UUID domain = UUID.randomUUID();
        UUID project = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        UUID paper = UUID.randomUUID();
        UUID run = UUID.randomUUID();
        UUID source = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        insert(
                "INSERT INTO users(id,normalized_email,display_name,system_role,status,created_at,updated_at) VALUES (?,?,'Actor','RESEARCHER','ACTIVE',?,?)",
                actor,
                actor + "@example.test",
                now,
                now);
        insert(
                "INSERT INTO research_domains(id,code,name,status,created_at,updated_at) VALUES (?,?,'Domain','ACTIVE',?,?)",
                domain,
                "domain-" + domain,
                now,
                now);
        insert(
                "INSERT INTO projects(id,name,research_domain_id,status,created_by_user_id,created_at,updated_at) VALUES (?,'Project',?,'ACTIVE',?,?,?)",
                project,
                domain,
                actor,
                now,
                now);
        insert(
                "INSERT INTO project_members(id,project_id,user_id,role,status,joined_at) VALUES (?,?,?,'OWNER','ACTIVE',?)",
                member,
                project,
                actor,
                now);
        insert(
                "INSERT INTO papers(id,project_id,canonical_title,content_sha256,created_at) VALUES (?,?,'Paper',?,?)",
                paper,
                project,
                "a".repeat(64),
                now);
        insert(
                "INSERT INTO paper_ingestion_runs(id,project_id,paper_id,requested_by_member_id,method,source_reference,idempotency_key,request_hash,status,created_at,updated_at) VALUES (?,?,?,?,'UPLOAD_PDF','upload','unique-run-key',?,'FINALIZED',?,?)",
                run,
                project,
                paper,
                member,
                "b".repeat(64),
                now,
                now);
        insert(
                "INSERT INTO paper_sources(id,project_id,paper_id,ingestion_run_id,method,metadata_source,full_text_source,original_reference,retrieved_at,final_object_key,mime_type,size_bytes,sha256,access_level,rights_basis,terms_checked_at,validation_summary,created_at) VALUES (?,?,?,?,'UPLOAD_PDF','USER','USER','upload',?,'private-key','application/pdf',100,?,'DOWNLOAD_ALLOWED','PROJECT_UPLOAD',?,'{}'::jsonb,?)",
                source,
                project,
                paper,
                run,
                now,
                "a".repeat(64),
                now,
                now);
        insert(
                "INSERT INTO project_papers(id,project_id,paper_id,source_id,selected_by_member_id,linked,status,created_at) VALUES (?,?,?,?,?,true,'READY',?)",
                UUID.randomUUID(),
                project,
                paper,
                source,
                member,
                now);
        insert("UPDATE papers SET publication_year=2024 WHERE id=?", paper);

        var matching =
                new PaperLibraryService.Filter(
                        "paper", 2024, "UPLOAD", "READY", false, "TITLE", "ASC");
        assertThat(library.count(project, matching)).isEqualTo(1);
        assertThat(library.list(project, 0, 20, matching)).hasSize(1);
        assertThat(
                        library.count(
                                project,
                                new PaperLibraryService.Filter(
                                        "absent", null, null, null, null, "ADDED_AT", "DESC")))
                .isZero();
        assertThat(
                        library.count(
                                project,
                                new PaperLibraryService.Filter(
                                        null, 2023, null, null, null, "ADDED_AT", "DESC")))
                .isZero();
        assertThat(
                        library.count(
                                project,
                                new PaperLibraryService.Filter(
                                        null,
                                        null,
                                        "SEMANTIC_SCHOLAR",
                                        null,
                                        null,
                                        "ADDED_AT",
                                        "DESC")))
                .isZero();
        assertThat(
                        library.count(
                                project,
                                new PaperLibraryService.Filter(
                                        null, null, null, null, true, "ADDED_AT", "DESC")))
                .isZero();

        assertThat(
                        library.count(
                                project,
                                new PaperLibraryService.Filter(
                                        null, null, null, null, null, "ADDED_AT", "DESC")))
                .isEqualTo(1);
        assertThat(
                        library.list(
                                project,
                                0,
                                20,
                                new PaperLibraryService.Filter(
                                        null, null, null, null, null, "ADDED_AT", "DESC")))
                .hasSize(1);
        assertThat(((PaperSourceEntity) library.find(project, paper)[2]).getAccessLevel())
                .isEqualTo("DOWNLOAD_ALLOWED");
        assertThat(((PaperSourceEntity) library.find(project, paper)[2]).getFinalObjectKey())
                .isEqualTo("private-key");
        assertThat(
                        library.count(
                                UUID.randomUUID(),
                                new PaperLibraryService.Filter(
                                        null, null, null, null, null, "ADDED_AT", "DESC")))
                .isZero();
        assertThat(library.find(UUID.randomUUID(), paper)).isNull();
        assertThat(library.unlink(project, paper)).isTrue();
        assertThat(
                        library.count(
                                project,
                                new PaperLibraryService.Filter(
                                        null, null, null, null, null, "ADDED_AT", "DESC")))
                .isZero();
        assertThat(library.find(project, paper)).isNull();
        assertThat(
                        ((Number)
                                        em.createNativeQuery(
                                                        "SELECT count(*) FROM paper_sources WHERE id=?1")
                                                .setParameter(1, source)
                                                .getSingleResult())
                                .longValue())
                .isEqualTo(1);
    }

    private void insert(String sql, Object... values) {
        StringBuilder numbered = new StringBuilder();
        int parameter = 0;
        for (char character : sql.toCharArray()) {
            if (character == '?') {
                numbered.append('?').append(++parameter);
            } else {
                numbered.append(character);
            }
        }
        var query = em.createNativeQuery(numbered.toString());
        for (int i = 0; i < values.length; i++) query.setParameter(i + 1, values[i]);
        query.executeUpdate();
        em.flush();
        em.clear();
    }
}
