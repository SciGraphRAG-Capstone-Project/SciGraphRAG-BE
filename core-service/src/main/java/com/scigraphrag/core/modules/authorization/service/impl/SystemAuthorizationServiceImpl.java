package com.scigraphrag.core.modules.authorization.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.authorization.service.SystemAuthorizationService;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.enums.UserSystemRole;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class SystemAuthorizationServiceImpl implements SystemAuthorizationService {
    private final IdentityDirectoryService identities;

    @Override
    public void requireAdministrator(UUID userId) {
        boolean administrator =
                identities
                        .findById(userId)
                        .filter(account -> account.status() == UserStatus.ACTIVE)
                        .filter(account -> account.systemRole() == UserSystemRole.ADMIN)
                        .isPresent();
        if (!administrator) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    ErrorCode.ADMIN_REQUIRED,
                    "Active Administrator role is required");
        }
    }
}
