package com.scigraphrag.core.modules.identity.service;

import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.enums.UserSystemRole;
import java.util.Optional;
import java.util.UUID;

public interface IdentityDirectoryService {
    Optional<UserAccount> findByNormalizedEmail(String normalizedEmail);

    Optional<UserAccount> findById(UUID userId);

    boolean isActive(UUID userId);

    record UserAccount(
            UUID id,
            String normalizedEmail,
            String displayName,
            UserStatus status,
            UserSystemRole systemRole) {
        public UserAccount(UUID id, String normalizedEmail, String displayName, UserStatus status) {
            this(id, normalizedEmail, displayName, status, UserSystemRole.RESEARCHER);
        }
    }
}
