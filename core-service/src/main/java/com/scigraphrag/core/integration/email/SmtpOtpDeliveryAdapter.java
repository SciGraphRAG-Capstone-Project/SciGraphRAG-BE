package com.scigraphrag.core.integration.email;

import com.scigraphrag.core.config.email.CoreEmailProperties;
import com.scigraphrag.core.config.security.AuthPolicyProperties;
import com.scigraphrag.core.modules.identity.otp.OtpDeliveryPort;
import com.scigraphrag.core.modules.identity.otp.OtpPurpose;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

@Component
@Profile({"prod", "local"})
@ConditionalOnProperty(
        prefix = "core.email",
        name = "transport",
        havingValue = "smtp",
        matchIfMissing = true)
@RequiredArgsConstructor
public final class SmtpOtpDeliveryAdapter implements OtpDeliveryPort {
    private final JavaMailSender mailSender;
    private final CoreEmailProperties emailProperties;
    private final AuthPolicyProperties policyProperties;

    @Override
    public void deliver(String normalizedEmail, OtpPurpose purpose, String oneTimeCode) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(emailProperties.from());
        message.setTo(normalizedEmail);
        message.setSubject(
                purpose == OtpPurpose.PASSWORD_RESET
                        ? "SciGraphRAG password reset"
                        : "SciGraphRAG email verification");
        message.setText(
                (purpose == OtpPurpose.PASSWORD_RESET
                                ? "Your SciGraphRAG password reset code is "
                                : "Your SciGraphRAG verification code is ")
                        + oneTimeCode
                        + ". It expires in "
                        + policyProperties.otpLifetime().toMinutes()
                        + " minutes.");
        try {
            mailSender.send(message);
        } catch (MailException exception) {
            throw new EmailDeliveryException(exception);
        }
    }

    public static final class EmailDeliveryException extends RuntimeException {
        EmailDeliveryException(Throwable cause) {
            super("Verification email delivery failed", cause);
        }
    }
}
