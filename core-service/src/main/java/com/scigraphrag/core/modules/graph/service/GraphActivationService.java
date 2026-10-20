package com.scigraphrag.core.modules.graph.service;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class GraphActivationService {

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public int activateReadyBuild(UUID buildId, UUID projectId) {
        jdbcTemplate.queryForList(
                "SELECT pg_advisory_xact_lock(hashtextextended(?::text, 0))", projectId);
        Integer ready =
                jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM (SELECT id FROM graph_builds WHERE id = ? AND project_id = ? AND status = 'READY' FOR UPDATE) candidate",
                        Integer.class,
                        buildId,
                        projectId);
        if (ready == null || ready != 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT, ErrorCode.BUILD_NOT_READY, "Graph build is not ready");
        }
        jdbcTemplate.update(
                "UPDATE graph_builds SET active = false WHERE project_id = ? AND active = true",
                projectId);
        int activated =
                jdbcTemplate.update(
                        "UPDATE graph_builds SET active = true, activated_at = now() WHERE id = ? AND project_id = ? AND status = 'READY' AND active = false",
                        buildId,
                        projectId);
        if (activated != 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.BUILD_VERSION_CONFLICT,
                    "Graph activation conflicted");
        }
        return activated;
    }
}
