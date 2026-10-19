package com.scigraphrag.core.modules.messaging.outbox;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OutboxClaimService {

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public int claimPendingOutbox(UUID eventId) {
        return jdbcTemplate.update(
                "UPDATE outbox_events SET status = 'PROCESSING', attempt_count = attempt_count + 1 WHERE event_id = ? AND status IN ('PENDING', 'RETRYING')",
                eventId);
    }
}
