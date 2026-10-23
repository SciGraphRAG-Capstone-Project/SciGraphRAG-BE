package com.scigraphrag.core.modules.authorization.service;

import java.util.UUID;

public interface SystemAuthorizationService {
    void requireAdministrator(UUID userId);
}
