package com.scigraphrag.core.modules.identity.service;

import com.scigraphrag.core.modules.identity.service.AuthApplicationService.AuthenticatedUser;
import java.util.UUID;

public interface ProfileService {
    AuthenticatedUser getProfile(UUID userId);

    AuthenticatedUser updateProfile(UUID userId, String displayName);
}
