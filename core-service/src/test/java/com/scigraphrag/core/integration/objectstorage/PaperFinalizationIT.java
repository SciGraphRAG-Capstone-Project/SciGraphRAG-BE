package com.scigraphrag.core.integration.objectstorage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.exception.PaperBatchCancelledException;
import com.scigraphrag.core.modules.paper.service.PaperCommitService;
import com.scigraphrag.core.modules.paper.service.PaperFinalizationService;
import com.scigraphrag.core.modules.paper.service.PaperFinalizationService.PaperInput;
import com.scigraphrag.core.modules.paper.service.PaperIngestionCheckpoint;
import com.scigraphrag.core.modules.paper.service.impl.PaperFinalizationServiceImpl;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;

@Testcontainers
@SpringBootTest
@ActiveProfiles("test")
class PaperFinalizationIT {
    private static final String BUCKET = "paper-101-test";

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    @Container
    static final GenericContainer<?> LOCALSTACK =
            new GenericContainer<>("localstack/localstack:4.14.0")
                    .withEnv("SERVICES", "s3")
                    .withExposedPorts(4566)
                    .waitingFor(
                            Wait.forHttp("/_localstack/health").forPort(4566).forStatusCode(200));

    @Autowired private JdbcTemplate jdbc;
    @Autowired private ProjectService projects;
    @Autowired private IdentityDirectoryService identities;
    @Autowired private PaperCommitService commit;
    private PaperFinalizationService service;
    private static S3Client s3;

    @DynamicPropertySource
    static void registerDatasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @BeforeAll
    static void setup() {
        s3 =
                S3Client.builder()
                        .endpointOverride(
                                URI.create(
                                        "http://"
                                                + LOCALSTACK.getHost()
                                                + ":"
                                                + LOCALSTACK.getMappedPort(4566)))
                        .region(Region.US_EAST_1)
                        .credentialsProvider(
                                StaticCredentialsProvider.create(
                                        AwsBasicCredentials.create("test", "test")))
                        .serviceConfiguration(
                                S3Configuration.builder().pathStyleAccessEnabled(true).build())
                        .build();
        s3.createBucket(CreateBucketRequest.builder().bucket(BUCKET).build());
    }

    @BeforeEach
    void prepareService() {
        service =
                new PaperFinalizationServiceImpl(
                        projects, identities, commit, new S3PaperStorage(s3, BUCKET));
    }

    @Test
    void finalizesReadablePdfAndDeduplicatesWithinProject() throws Exception {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);
        byte[] pdf = readablePdf();
        PaperInput first = input(project, actor, "10.123/example", UUID.randomUUID().toString());
        var created = service.finalizePaperWithOutcome(first, new ByteArrayInputStream(pdf));
        UUID paperId = created.paperId();
        var duplicate =
                service.finalizePaperWithOutcome(
                        input(
                                project,
                                actor,
                                "https://doi.org/10.123/example",
                                UUID.randomUUID().toString()),
                        new ByteArrayInputStream(pdf));
        var replay = service.finalizePaperWithOutcome(first, new ByteArrayInputStream(pdf));
        assertThat(created.outcome()).isEqualTo("CREATED");
        assertThat(duplicate.paperId()).isEqualTo(paperId);
        assertThat(duplicate.outcome()).isEqualTo("REUSED");
        assertThat(replay.paperId()).isEqualTo(paperId);
        assertThat(replay.outcome()).isEqualTo("REPLAYED");
        assertThatThrownBy(
                        () ->
                                service.finalizePaper(
                                        first,
                                        new ByteArrayInputStream(
                                                readablePdf("Different scientific content"))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM papers WHERE project_id = ?",
                                Integer.class,
                                project))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM paper_sources WHERE project_id = ?",
                                Integer.class,
                                project))
                .isEqualTo(2);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM project_papers WHERE project_id = ? AND linked",
                                Integer.class,
                                project))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(DISTINCT ingestion_run_id) FROM paper_sources WHERE paper_id = ?",
                                Integer.class,
                                paperId))
                .isEqualTo(2);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(DISTINCT final_object_key) FROM paper_sources WHERE paper_id = ?",
                                Integer.class,
                                paperId))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM paper_processing_runs WHERE project_id = ? AND paper_id = ?",
                                Integer.class,
                                project,
                                paperId))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM outbox_events WHERE aggregate_id IN "
                                        + "(SELECT id FROM paper_processing_runs WHERE project_id = ? AND paper_id = ?)",
                                Integer.class,
                                project,
                                paperId))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT DISTINCT access_level FROM paper_sources WHERE paper_id = ?",
                                String.class,
                                paperId))
                .isEqualTo("PREVIEW_ONLY");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT canonical_title FROM papers WHERE id = ?",
                                String.class,
                                paperId))
                .isEqualTo("Research paper");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT metadata_snapshot->>'title' FROM papers WHERE id = ?",
                                String.class,
                                paperId))
                .isEqualTo("Research paper");
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "UPDATE paper_sources SET rights_basis = 'changed' WHERE paper_id = ?",
                                        paperId))
                .isInstanceOf(DataAccessException.class);
        assertThat(
                        s3.listObjectsV2(
                                        ListObjectsV2Request.builder()
                                                .bucket(BUCKET)
                                                .prefix("projects/" + project)
                                                .build())
                                .contents())
                .hasSize(1);
        assertThatThrownBy(
                        () ->
                                service.finalizePaper(
                                        input(
                                                project,
                                                actor,
                                                "10.123/example",
                                                UUID.randomUUID().toString()),
                                        new ByteArrayInputStream(
                                                readablePdf("Different scientific content"))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsInvalidPdfWithoutLibraryOrObject() {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);
        assertThatThrownBy(
                        () ->
                                service.finalizePaper(
                                        input(project, actor, null, UUID.randomUUID().toString()),
                                        new ByteArrayInputStream("invalid".getBytes())))
                .isInstanceOf(Exception.class);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM papers WHERE project_id = ?",
                                Integer.class,
                                project))
                .isZero();
        assertThat(
                        s3.listObjectsV2(
                                        ListObjectsV2Request.builder()
                                                .bucket(BUCKET)
                                                .prefix("projects/" + project)
                                                .build())
                                .contents())
                .isEmpty();
    }

    @Test
    void rejectsUploadWithoutPdfTitleMetadata() throws Exception {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);
        assertThatThrownBy(
                        () ->
                                service.finalizePaper(
                                        input(project, actor, null, UUID.randomUUID().toString()),
                                        new ByteArrayInputStream(
                                                readablePdf("Machine readable text", null))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Title metadata");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM papers WHERE project_id = ?",
                                Integer.class,
                                project))
                .isZero();
    }

    @Test
    void rejectsScannedOnlyPdfAndUnrelatedActor() throws Exception {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);
        byte[] blankPdf = readablePdf("");
        assertThatThrownBy(
                        () ->
                                service.finalizePaper(
                                        input(project, actor, null, UUID.randomUUID().toString()),
                                        new ByteArrayInputStream(blankPdf)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                service.finalizePaper(
                                        input(
                                                project,
                                                UUID.randomUUID(),
                                                null,
                                                UUID.randomUUID().toString()),
                                        new ByteArrayInputStream(readablePdf())))
                .isInstanceOf(Exception.class);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM papers WHERE project_id = ?",
                                Integer.class,
                                project))
                .isZero();
        assertThat(
                        s3.listObjectsV2(
                                        ListObjectsV2Request.builder()
                                                .bucket(BUCKET)
                                                .prefix("projects/" + project)
                                                .build())
                                .contents())
                .isEmpty();
    }

    @Test
    void cancellationAtStorageCheckpointsLeavesNoPaperOrOrphanObject() throws Exception {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);
        byte[] pdf = readablePdf();
        for (var cancelledAt :
                new PaperIngestionCheckpoint.Stage[] {
                    PaperIngestionCheckpoint.Stage.BEFORE_STAGING,
                    PaperIngestionCheckpoint.Stage.BEFORE_VALIDATION,
                    PaperIngestionCheckpoint.Stage.BEFORE_FINALIZATION
                }) {
            var visited = new java.util.ArrayList<PaperIngestionCheckpoint.Stage>();
            PaperIngestionCheckpoint checkpoint =
                    stage -> {
                        visited.add(stage);
                        if (stage == cancelledAt) throw new PaperBatchCancelledException();
                    };
            assertThatThrownBy(
                            () ->
                                    service.finalizePaper(
                                            input(
                                                    project,
                                                    actor,
                                                    null,
                                                    UUID.randomUUID().toString()),
                                            new ByteArrayInputStream(pdf),
                                            checkpoint))
                    .isInstanceOf(PaperBatchCancelledException.class);
            assertThat(visited).contains(cancelledAt);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT count(*) FROM papers WHERE project_id=?",
                                    Integer.class,
                                    project))
                    .isZero();
            assertThat(
                            s3.listObjectsV2(
                                            ListObjectsV2Request.builder()
                                                    .bucket(BUCKET)
                                                    .prefix("projects/" + project)
                                                    .build())
                                    .contents())
                    .isEmpty();
        }
    }

    @Test
    void objectIntentMustBeRecordedBeforeAnyStorageWrite() throws Exception {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);
        var recorded = new java.util.concurrent.atomic.AtomicBoolean();
        PaperIngestionCheckpoint checkpoint =
                new PaperIngestionCheckpoint() {
                    @Override
                    public void check(Stage stage) {}

                    @Override
                    public void recordObjectIntent(
                            String staging, String finalKey, String sha256, long size) {
                        recorded.set(true);
                        throw new PaperBatchCancelledException();
                    }
                };
        assertThatThrownBy(
                        () ->
                                service.finalizePaper(
                                        input(project, actor, null, UUID.randomUUID().toString()),
                                        new ByteArrayInputStream(readablePdf()),
                                        checkpoint))
                .isInstanceOf(PaperBatchCancelledException.class);
        assertThat(recorded).isTrue();
        assertThat(
                        s3.listObjectsV2(
                                        ListObjectsV2Request.builder()
                                                .bucket(BUCKET)
                                                .prefix("projects/" + project)
                                                .build())
                                .contents())
                .isEmpty();
    }

    @Test
    void extractsExplicitEmbeddedUploadMetadata() throws Exception {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);

        UUID paperId =
                service.finalizePaper(
                        input(project, actor, null, UUID.randomUUID().toString()),
                        new ByteArrayInputStream(readablePdfWithMetadata()));

        Map<String, Object> row =
                jdbc.queryForMap(
                        "SELECT normalized_doi,normalized_arxiv_id,publication_year,authors_json::text AS authors,venue,abstract_text FROM papers WHERE id=?",
                        paperId);
        assertThat(row.get("normalized_doi")).isEqualTo("10.5555/embedded");
        assertThat(row.get("normalized_arxiv_id")).isEqualTo("2601.01234");
        assertThat(row.get("publication_year")).isEqualTo(2026);
        assertThat(row.get("authors").toString()).contains("Ada Researcher", "Grace Scientist");
        assertThat(row.get("venue")).isEqualTo("Embedded Systems Journal");
        assertThat(row.get("abstract_text")).isEqualTo("An embedded abstract.");
    }

    @Test
    void enrichesMissingIdentifiersWhenImportReusesUploadedContent() throws Exception {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);
        byte[] pdf = readablePdf();
        UUID paperId =
                service.finalizePaper(
                        input(project, actor, null, UUID.randomUUID().toString()),
                        new ByteArrayInputStream(pdf));
        PaperInput imported =
                new PaperInput(
                        project,
                        actor,
                        "Research paper",
                        "10.7777/reused",
                        "2601.00001",
                        "SEMANTIC_SCHOLAR",
                        "provider-1",
                        "DOI",
                        "10.7777/reused",
                        "SEMANTIC_SCHOLAR",
                        "https://arxiv.org/pdf/2601.00001",
                        "DOWNLOAD_ALLOWED",
                        "CC_BY",
                        null,
                        UUID.randomUUID().toString(),
                        "2601.00001v1",
                        "CC_BY",
                        "https://creativecommons.org/licenses/by/4.0",
                        "ARXIV_CC_BY_CC0_V1",
                        2026);

        var reused = service.finalizePaperWithOutcome(imported, new ByteArrayInputStream(pdf));

        assertThat(reused.paperId()).isEqualTo(paperId);
        assertThat(reused.outcome()).isEqualTo("REUSED");
        Map<String, Object> row =
                jdbc.queryForMap(
                        "SELECT normalized_doi,normalized_arxiv_id,provider,normalized_provider_id,publication_year FROM papers WHERE id=?",
                        paperId);
        assertThat(row.get("normalized_doi")).isEqualTo("10.7777/reused");
        assertThat(row.get("normalized_arxiv_id")).isEqualTo("2601.00001");
        assertThat(row.get("provider")).isEqualTo("semantic_scholar");
        assertThat(row.get("normalized_provider_id")).isEqualTo("provider-1");
        assertThat(row.get("publication_year")).isEqualTo(2026);
    }

    private UUID seedProject(UUID actor) {
        UUID domain = UUID.randomUUID();
        UUID project = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        jdbc.update(
                "INSERT INTO users (id, normalized_email, display_name, system_role, status, created_at, updated_at) VALUES (?, ?, 'Paper actor', 'RESEARCHER', 'ACTIVE', ?, ?)",
                actor,
                actor + "@example.test",
                now,
                now);
        jdbc.update(
                "INSERT INTO research_domains (id, code, name, status, created_at, updated_at) VALUES (?, ?, 'Paper domain', 'ACTIVE', ?, ?)",
                domain,
                "paper-" + domain,
                now,
                now);
        jdbc.update(
                "INSERT INTO projects (id, name, research_domain_id, status, created_by_user_id, created_at, updated_at) VALUES (?, 'Paper project', ?, 'ACTIVE', ?, ?, ?)",
                project,
                domain,
                actor,
                now,
                now);
        jdbc.update(
                "INSERT INTO project_members (id, project_id, user_id, role, status, joined_at) VALUES (?, ?, ?, 'OWNER', 'ACTIVE', ?)",
                UUID.randomUUID(),
                project,
                actor,
                now);
        return project;
    }

    private static PaperInput input(UUID project, UUID actor, String doi, String key) {
        return new PaperInput(
                project,
                actor,
                null,
                doi,
                null,
                null,
                null,
                "UPLOAD_PDF",
                "upload",
                "user",
                "user",
                "PREVIEW_ONLY",
                "user-attestation",
                "attestation-v1",
                key);
    }

    private static byte[] readablePdf() throws Exception {
        return readablePdf("Machine readable scientific research paper");
    }

    private static byte[] readablePdf(String text) throws Exception {
        return readablePdf(text, "Research paper");
    }

    private static byte[] readablePdf(String text, String title) throws Exception {
        try (var document = new PDDocument();
                var output = new ByteArrayOutputStream()) {
            document.getDocumentInformation().setTitle(title);
            var page = new PDPage();
            document.addPage(page);
            try (var content = new PDPageContentStream(document, page)) {
                if (!text.isEmpty()) {
                    content.beginText();
                    content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    content.newLineAtOffset(50, 700);
                    content.showText(text);
                    content.endText();
                }
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    private static byte[] readablePdfWithMetadata() throws Exception {
        try (var document = new PDDocument();
                var output = new ByteArrayOutputStream()) {
            var info = document.getDocumentInformation();
            info.setTitle("Embedded metadata paper");
            info.setAuthor("Ada Researcher; Grace Scientist");
            info.setCustomMetadataValue("DOI", "https://doi.org/10.5555/embedded");
            info.setCustomMetadataValue("arXiv", "arXiv:2601.01234");
            info.setCustomMetadataValue("PublicationYear", "2026");
            info.setCustomMetadataValue("Venue", "Embedded Systems Journal");
            info.setCustomMetadataValue("Abstract", "An embedded abstract.");
            var page = new PDPage();
            document.addPage(page);
            try (var content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(50, 700);
                content.showText("Machine readable embedded metadata paper");
                content.endText();
            }
            document.save(output);
            return output.toByteArray();
        }
    }
}
