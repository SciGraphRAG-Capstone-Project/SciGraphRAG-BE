package com.scigraphrag.core.modules.project.service;

import java.time.Instant;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("!prod & !local")
public final class SafeInvitationDeliveryAdapter implements InvitationDeliveryPort {
    @Override
    public void deliver(String normalizedEmail, String invitationToken, Instant expiresAt) {
        // Deterministic test/default boundary: invitation credentials must never enter logs.
    }
}
