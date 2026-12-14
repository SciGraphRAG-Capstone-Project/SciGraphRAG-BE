package com.scigraphrag.core.modules.audit.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.authorization.service.SystemAuthorizationService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/overview")
@RequiredArgsConstructor
public class AdminOverviewController {
    private final SystemAuthorizationService authorization;
    private final JdbcTemplate jdbc;

    public record Overview(
            long accounts,
            long activeAccounts,
            long suspendedAccounts,
            long projects,
            long activeProjects,
            long papers,
            long papersWithoutAbstract,
            long builds,
            long activeBuilds,
            long runningJobs,
            long failedJobsLast7Days) {}

    @GetMapping
    public ApiResponse<Overview> overview(@CurrentUserId UUID actorUserId) {
        authorization.requireAdministrator(actorUserId);
        return ApiResponse.of(
                200,
                "Administration overview retrieved",
                new Overview(
                        count("SELECT count(*) FROM users WHERE soft_deleted_at IS NULL"),
                        count(
                                "SELECT count(*) FROM users WHERE soft_deleted_at IS NULL AND status = 'ACTIVE'"),
                        count(
                                "SELECT count(*) FROM users WHERE soft_deleted_at IS NULL AND status = 'SUSPENDED'"),
                        count("SELECT count(*) FROM projects"),
                        count("SELECT count(*) FROM projects WHERE status = 'ACTIVE'"),
                        count("SELECT count(*) FROM papers"),
                        count(
                                "SELECT count(*) FROM papers WHERE abstract_text IS NULL OR btrim(abstract_text) = ''"),
                        count("SELECT count(*) FROM graph_builds"),
                        count("SELECT count(*) FROM graph_builds WHERE active = true"),
                        count("SELECT count(*) FROM ai_jobs WHERE status IN ('QUEUED', 'RUNNING')"),
                        count(
                                "SELECT count(*) FROM ai_jobs WHERE status = 'FAILED' AND updated_at >= now() - interval '7 days'")));
    }

    private long count(String sql) {
        Long result = jdbc.queryForObject(sql, Long.class);
        return result == null ? 0 : result;
    }
}
