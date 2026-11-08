package com.scigraphrag.core.modules.identity.service;

import java.util.UUID;

public interface GoogleIdentityLinkingService {
    AuthApplicationService.AuthenticatedUser link(UUID userId, String rawIdToken);
}
