package com.scigraphrag.core.modules.identity.service;

import com.scigraphrag.core.modules.identity.enums.UserStatus;
import java.util.List;
import java.util.UUID;

public interface UserAdministrationService {
    UserPage listUsers(UUID actorUserId, int page, int size, UserStatus status);

    UserPage listDeletedUsers(UUID actorUserId, int page, int size);

    AuthApplicationService.AuthenticatedUser updateStatus(
            UUID actorUserId, UUID targetUserId, UserStatus status, String reason);

    void softDelete(UUID actorUserId, UUID targetUserId);

    AuthApplicationService.AuthenticatedUser restore(UUID actorUserId, UUID targetUserId);

    record PageView(
            int page, int size, long totalElements, int totalPages, boolean first, boolean last) {}

    record UserPage(List<AuthApplicationService.AuthenticatedUser> items, PageView page) {}
}
