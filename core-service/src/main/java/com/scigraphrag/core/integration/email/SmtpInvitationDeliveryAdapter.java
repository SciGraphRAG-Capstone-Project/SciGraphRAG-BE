package com.scigraphrag.core.integration.email;

import com.scigraphrag.core.config.email.CoreEmailProperties;
import com.scigraphrag.core.config.security.CoreSecurityProperties;
import com.scigraphrag.core.modules.project.service.InvitationDeliveryPort;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

@Component
@Profile({"prod", "local"})
@RequiredArgsConstructor
public final class SmtpInvitationDeliveryAdapter implements InvitationDeliveryPort {
    private static final DateTimeFormatter EXPIRY_FORMAT =
            DateTimeFormatter.ofPattern("d MMMM uuuu 'at' HH:mm 'UTC'", Locale.ENGLISH)
                    .withZone(ZoneOffset.UTC);

    private final JavaMailSender mailSender;
    private final CoreEmailProperties emailProperties;
    private final CoreSecurityProperties securityProperties;

    @Override
    public void deliver(String normalizedEmail, String invitationToken, Instant expiresAt) {
        String readableExpiry = EXPIRY_FORMAT.format(expiresAt);
        String invitationUrl =
                URI.create(securityProperties.webOrigin())
                        .resolve(
                                "/project-invitations/"
                                        + URLEncoder.encode(
                                                invitationToken, StandardCharsets.UTF_8))
                        .toString();
        String plainText =
                "You have been invited to collaborate on a SciGraphRAG Project.\n\n"
                        + "View the invitation and choose whether to accept or decline:\n"
                        + invitationUrl
                        + "\n\nThis invitation expires at "
                        + readableExpiry
                        + "\n\nIf you were not expecting this invitation, you can ignore this email.";
        String html =
                "<div style=\"font-family:Arial,sans-serif;max-width:560px;margin:auto;"
                        + "color:#24292f;line-height:1.5\">"
                        + "<h2>You're invited to collaborate on SciGraphRAG</h2>"
                        + "<p>View the Project invitation, then choose whether to accept or decline.</p>"
                        + "<p style=\"text-align:center;margin:32px 0\"><a href=\""
                        + HtmlUtils.htmlEscape(invitationUrl)
                        + "\" style=\"background:#238636;color:#fff;padding:12px 20px;"
                        + "text-decoration:none;border-radius:6px\">View invitation</a></p>"
                        + "<p>This invitation expires at "
                        + readableExpiry
                        + ".</p><hr>"
                        + "<p>Button not working? Copy and paste this link into your browser:<br>"
                        + "<a href=\""
                        + HtmlUtils.htmlEscape(invitationUrl)
                        + "\">"
                        + HtmlUtils.htmlEscape(invitationUrl)
                        + "</a></p>"
                        + "<p>If you were not expecting this invitation, you can ignore this email."
                        + "</p></div>";
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper =
                    new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
            helper.setFrom(emailProperties.from());
            helper.setTo(normalizedEmail);
            helper.setSubject("SciGraphRAG Project invitation");
            helper.setText(plainText, html);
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
