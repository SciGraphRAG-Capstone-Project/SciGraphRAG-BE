package com.scigraphrag.core.integration.email;

import com.scigraphrag.core.config.email.CoreEmailProperties;
import com.scigraphrag.core.config.security.CoreSecurityProperties;
import com.scigraphrag.core.modules.project.service.InvitationDeliveryPort;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

@Component
@Profile({"prod", "local"})
@ConditionalOnProperty(
        prefix = "core.email",
        name = "transport",
        havingValue = "smtp",
        matchIfMissing = true)
@RequiredArgsConstructor
public final class SmtpInvitationDeliveryAdapter implements InvitationDeliveryPort {
    private final JavaMailSender mailSender;
    private final CoreEmailProperties emailProperties;
    private final CoreSecurityProperties securityProperties;

    @Override
    public void deliver(String normalizedEmail, String invitationToken, Instant expiresAt) {
        InvitationEmailContent content =
                InvitationEmailContent.create(securityProperties, invitationToken, expiresAt);
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper =
                    new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
            helper.setFrom(emailProperties.from());
            helper.setTo(normalizedEmail);
            helper.setSubject("SciGraphRAG Project invitation");
            helper.setText(content.text(), content.html());
            mailSender.send(message);
        } catch (MessagingException | MailException exception) {
            throw new InvitationEmailDeliveryException(exception);
        }
    }

    public static final class InvitationEmailDeliveryException extends RuntimeException {
        InvitationEmailDeliveryException(Throwable cause) {
            super("Project invitation email delivery failed", cause);
        }
    }
}
