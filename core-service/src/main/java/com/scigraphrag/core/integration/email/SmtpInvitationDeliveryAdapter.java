package com.scigraphrag.core.integration.email;

import com.scigraphrag.core.config.email.CoreEmailProperties;
import com.scigraphrag.core.modules.project.service.InvitationDeliveryPort;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

@Component
@Profile({"prod", "local"})
@RequiredArgsConstructor
public final class SmtpInvitationDeliveryAdapter implements InvitationDeliveryPort {
    private final JavaMailSender mailSender;
    private final CoreEmailProperties emailProperties;

    @Override
    public void deliver(String normalizedEmail, String invitationToken, Instant expiresAt) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(emailProperties.from());
        message.setTo(normalizedEmail);
        message.setSubject("SciGraphRAG Project invitation");
        message.setText(
                "Use this one-time invitation token to join the Project: "
                        + invitationToken
                        + ". It expires at "
                        + expiresAt
                        + ".");
        try {
            mailSender.send(message);
        } catch (MailException exception) {
            throw new InvitationEmailDeliveryException(exception);
        }
    }

    public static final class InvitationEmailDeliveryException extends RuntimeException {
        InvitationEmailDeliveryException(Throwable cause) {
            super("Project invitation email delivery failed", cause);
        }
    }
}
