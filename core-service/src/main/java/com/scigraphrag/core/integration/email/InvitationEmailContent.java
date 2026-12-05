package com.scigraphrag.core.integration.email;

import com.scigraphrag.core.config.security.CoreSecurityProperties;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.web.util.HtmlUtils;

record InvitationEmailContent(String text, String html) {
    private static final DateTimeFormatter EXPIRY_FORMAT =
            DateTimeFormatter.ofPattern("d MMMM uuuu 'at' HH:mm 'UTC'", Locale.ENGLISH)
                    .withZone(ZoneOffset.UTC);

    static InvitationEmailContent create(
            CoreSecurityProperties securityProperties, String invitationToken, Instant expiresAt) {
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
        return new InvitationEmailContent(plainText, html);
    }
}
