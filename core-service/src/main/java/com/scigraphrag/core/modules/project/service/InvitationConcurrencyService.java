package com.scigraphrag.core.modules.project.service;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class InvitationConcurrencyService {

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public int acceptInvitation(UUID invitationId, UUID inviteeUserId) {
        return jdbcTemplate.update(
                "UPDATE project_invitations SET status = 'ACCEPTED', accepted_at = now() WHERE id = ? AND invitee_user_id = ? AND status = 'PENDING' AND expires_at > now()",
                invitationId,
                inviteeUserId);
    }
}
