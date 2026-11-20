package com.scigraphrag.core.modules.project.service;

import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.repository.ProjectJpaRepository;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ExpiredProjectPurgeJob {
    private final ProjectJpaRepository projects;
    private final ExpiredProjectPurger purger;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${core.project.purge-interval-ms:3600000}")
    public void run() {
        projects.findExpiredRecycleBinIds(
                        ProjectStatus.RECYCLE_BIN, clock.instant(), PageRequest.of(0, 100))
                .forEach(purger::purgeIfExpired);
    }
}
