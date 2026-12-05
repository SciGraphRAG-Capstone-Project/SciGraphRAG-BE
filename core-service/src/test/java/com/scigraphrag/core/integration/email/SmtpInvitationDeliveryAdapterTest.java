package com.scigraphrag.core.integration.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.config.email.CoreEmailProperties;
import com.scigraphrag.core.support.SecurityTestProperties;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.time.Instant;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.javamail.JavaMailSender;

class SmtpInvitationDeliveryAdapterTest {
    @Test
    void sendsClickableInvitationAndReadableExpiryWithoutSeparateToken() throws Exception {
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage())
                .thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        CoreEmailProperties email =
                new CoreEmailProperties(
                        "smtp",
                        "smtp.example.test",
                        587,
                        "user",
                        "password",
                        true,
                        "noreply@example.test",
                        null,
                        null);
        SmtpInvitationDeliveryAdapter adapter =
                new SmtpInvitationDeliveryAdapter(
                        sender, email, SecurityTestProperties.security("http://localhost:5173/"));

        adapter.deliver(
                "invitee@example.test", "test-token_123", Instant.parse("2026-12-06T00:00:00Z"));

        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(sent.capture());
        MimeMessage message = sent.getValue();
        message.saveChanges();
        assertThat(message.getAllRecipients())
                .extracting(Object::toString)
                .contains("invitee@example.test");
        assertThat(message.getSubject()).isEqualTo("SciGraphRAG Project invitation");
        Part plain = findPart(message, "text/plain");
        Part html = findPart(message, "text/html");
        String url = "http://localhost:5173/project-invitations/test-token_123";
        assertThat(plain.getContentType()).startsWith("text/plain");
        assertThat(plain.getContent().toString())
                .contains(url, "This invitation expires at 6 December 2026 at 00:00 UTC")
                .doesNotContain("Invitation token:", "2026-12-06T00:00:00Z");
        assertThat(html.getContentType()).startsWith("text/html");
        assertThat(html.getContent().toString())
                .contains(
                        "href=\"" + url + "\"",
                        "View invitation",
                        "This invitation expires at 6 December 2026 at 00:00 UTC")
                .doesNotContain("Invitation token:", "2026-12-06T00:00:00Z");
    }

    private static Part findPart(Part part, String mimeType) throws Exception {
        if (part.isMimeType(mimeType)) return part;
        if (part.getContent() instanceof Multipart multipart) {
            for (int index = 0; index < multipart.getCount(); index++) {
                Part found = findPart(multipart.getBodyPart(index), mimeType);
                if (found != null) return found;
            }
        }
        return null;
    }
}
