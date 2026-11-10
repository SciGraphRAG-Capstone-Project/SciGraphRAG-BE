package com.scigraphrag.core.modules.project.service;

import java.time.Instant;

/** Delivers the one-time invitation credential without exposing it through the public API. */
public interface InvitationDeliveryPort {
    void deliver(String normalizedEmail, String invitationToken, Instant expiresAt);
}
