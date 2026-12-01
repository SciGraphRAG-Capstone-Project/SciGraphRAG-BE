package com.scigraphrag.core.modules.paper.service;

import com.scigraphrag.core.config.paper.PaperProcessingProperties;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class PaperProcessingRecoveryJob {
    private static final Duration MINIMUM_STALE_AGE = Duration.ofMinutes(30);

    private final JdbcTemplate jdbc;
    private final PaperProcessingProperties properties;

    @Scheduled(fixedDelayString = "${core.paper.processing-recovery-interval-ms:60000}")
    @Transactional
    public void failStrandedRuns() {
        long staleAfterSeconds =
                Math.max(
                        MINIMUM_STALE_AGE.toSeconds(),
                        Math.round(properties.timeoutSeconds() * 10));
        jdbc.update(
                "UPDATE paper_processing_runs SET status='FAILED', "
                        + "issue_codes=jsonb_build_array('PROCESSING_RESULT_TIMEOUT'), completed_at=now() "
                        + "WHERE status IN ('QUEUED','RUNNING') "
                        + "AND created_at < now() - make_interval(secs => ?)",
                staleAfterSeconds);
        jdbc.update(
                "UPDATE project_papers occurrence SET status=CASE WHEN EXISTS ("
                        + "SELECT 1 FROM paper_processing_runs successful "
                        + "WHERE successful.project_id=occurrence.project_id "
                        + "AND successful.paper_id=occurrence.paper_id "
                        + "AND successful.source_id=occurrence.source_id "
                        + "AND successful.status IN ('READY','PARTIAL')) THEN 'READY' ELSE 'FAILED' END "
                        + "WHERE occurrence.linked=true AND occurrence.status='PROCESSING' "
                        + "AND NOT EXISTS (SELECT 1 FROM paper_processing_runs active "
                        + "WHERE active.project_id=occurrence.project_id "
                        + "AND active.paper_id=occurrence.paper_id "
                        + "AND active.source_id=occurrence.source_id "
                        + "AND active.status IN ('QUEUED','RUNNING'))");
    }
}
