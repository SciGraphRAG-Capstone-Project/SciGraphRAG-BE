package com.scigraphrag.core.modules.identity.service;

import com.scigraphrag.core.modules.identity.enums.UserStatus;
import java.util.UUID;

public interface UserAdministrationService {
    AuthApplicationService.AuthenticatedUser updateStatus(
            UUID actorUserId, UUID targetUserId, UserStatus status, String reason);

    void softDelete(UUID actorUserId, UUID targetUserId);
}
