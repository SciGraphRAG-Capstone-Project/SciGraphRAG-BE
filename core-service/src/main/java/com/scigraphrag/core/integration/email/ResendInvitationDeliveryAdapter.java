package com.scigraphrag.core.integration.email;

import com.scigraphrag.core.config.security.CoreSecurityProperties;
import com.scigraphrag.core.modules.project.service.InvitationDeliveryPort;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("prod")
@ConditionalOnProperty(prefix = "core.email", name = "transport", havingValue = "resend")
@RequiredArgsConstructor
public final class ResendInvitationDeliveryAdapter implements InvitationDeliveryPort {
    private final ResendEmailClient emailClient;
    private final CoreSecurityProperties securityProperties;

    @Override
    public void deliver(String normalizedEmail, String invitationToken, Instant expiresAt) {
        InvitationEmailContent content =
                InvitationEmailContent.create(securityProperties, invitationToken, expiresAt);
        emailClient.send(
                normalizedEmail, "SciGraphRAG Project invitation", content.text(), content.html());
    }
}
