package com.scigraphrag.core.modules.project.service;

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
public class InvitationConcurrencyService {

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public int acceptInvitation(UUID invitationId, UUID inviteeUserId) {
        int updated =
                jdbcTemplate.update(
                        "UPDATE project_invitations SET status = 'ACCEPTED', accepted_at = now() WHERE id = ? AND invitee_user_id = ? AND status = 'PENDING' AND expires_at > now()",
                        invitationId,
                        inviteeUserId);
        if (updated != 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Invitation is not claimable");
        }
        return updated;
    }
}
