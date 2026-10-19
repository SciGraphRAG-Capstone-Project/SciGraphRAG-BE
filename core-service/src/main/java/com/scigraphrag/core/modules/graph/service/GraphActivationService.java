package com.scigraphrag.core.modules.graph.service;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class GraphActivationService {

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public int activateReadyBuild(UUID buildId, UUID projectId) {
        jdbcTemplate.update(
                "UPDATE graph_builds SET active = false WHERE project_id = ? AND active = true",
                projectId);
        return jdbcTemplate.update(
                "UPDATE graph_builds SET active = true, activated_at = now() WHERE id = ? AND project_id = ? AND status = 'READY' AND active = false",
                buildId,
                projectId);
    }
}
