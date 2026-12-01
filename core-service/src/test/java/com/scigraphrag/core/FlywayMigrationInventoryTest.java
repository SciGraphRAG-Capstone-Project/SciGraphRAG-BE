package com.scigraphrag.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class FlywayMigrationInventoryTest {

    private static final Path MIGRATION_DIRECTORY = Path.of("src/main/resources/db/migration");

    @Test
    void migrationInventoryKeepsHistoryAndEndsWithResearcherCurationEscalation()
            throws IOException {
        List<String> migrations;
        try (var files = Files.list(MIGRATION_DIRECTORY)) {
            migrations = files.map(path -> path.getFileName().toString()).sorted().toList();
        }

        assertThat(migrations)
                .contains(
                        "V202610181900__create_core_relational_baseline.sql",
                        "V202610201200__add_auth_rotation_lineage.sql",
                        "V202610201300__protect_immutable_decision_fields.sql",
                        "V202610220115__add_payment_plan_reference.sql")
                .contains("V202611191200__allow_password_reset_otp.sql")
                .contains("V202611211200__create_direct_project_paper_library.sql")
                .contains("V202611231200__add_paper_ingestion_batches.sql")
                .contains("V202611231300__add_paper_batch_recovery.sql")
                .contains("V202611251300__project_paper_download_policy.sql")
                .contains("V202611251400__create_project_graph_build_state.sql")
                .contains("V202611251500__create_paper_processing_lineage.sql")
                .contains("V202611271200__create_graph_research_workflows.sql")
                .contains("V202611291700__track_project_paper_processing_status.sql")
                .contains("V202611291830__add_paper_processing_state.sql")
                .contains("V202611301000__create_llm_chat_sessions.sql")
                .contains("V202611301100__save_individual_hidden_paths.sql")
                .contains("V202611301200__add_curation_approval_workflow.sql")
                .contains("V202611301300__add_processing_versions_and_manual_graph_activation.sql")
                .contains("V202611301400__enforce_single_published_ontology.sql")
                .contains("V202611301500__allow_optional_permission_override_reason.sql")
                .contains("V202611301600__allow_ownership_transfer_decline_and_cancel.sql")
                .endsWith("V202612011500__add_graph_build_status_history.sql");
    }

    @Test
    void reconciliationDoesNotFreezeUnresolvedInvitationPolicyOrKeepTopicPointer()
            throws IOException {
        String sql =
                Files.readString(
                        MIGRATION_DIRECTORY.resolve(
                                "V202611080100__reconcile_current_backend_with_business_baseline.sql"),
                        StandardCharsets.UTF_8);

        assertThat(sql)
                .contains("ALTER TABLE projects DROP COLUMN active_topic_profile_id")
                .contains("CREATE INDEX ix_project_invitations_pending_email")
                .contains(
                        "CHECK (status <> 'PENDING' OR expires_at = created_at + INTERVAL '7 days')")
                .contains("CREATE TRIGGER trg_projects_business_baseline")
                .contains("CREATE TRIGGER trg_project_member_permission_override_policy")
                .doesNotContain("CREATE UNIQUE INDEX uq_project_invitations_pending_email");
    }

    @Test
    void membershipMigrationFreezesApprovedInvitationAndRecoveryPolicies() throws IOException {
        String sql =
                Files.readString(
                        MIGRATION_DIRECTORY.resolve(
                                "V202611091900__complete_membership_lifecycle.sql"),
                        StandardCharsets.UTF_8);

        assertThat(sql)
                .contains("CREATE UNIQUE INDEX uq_project_invitations_pending_email")
                .contains("CREATE TABLE project_ownership_transfers")
                .contains("CREATE TABLE ownership_recovery_cases")
                .contains("ck_ownership_recovery_distinct_admins");
    }
}
