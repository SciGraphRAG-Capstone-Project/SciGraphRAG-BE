package com.scigraphrag.core.integration.email;

import com.scigraphrag.core.config.security.AuthPolicyProperties;
import com.scigraphrag.core.modules.identity.otp.OtpDeliveryPort;
import com.scigraphrag.core.modules.identity.otp.OtpPurpose;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("prod")
@ConditionalOnProperty(prefix = "core.email", name = "transport", havingValue = "resend")
@RequiredArgsConstructor
public final class ResendOtpDeliveryAdapter implements OtpDeliveryPort {
    private final ResendEmailClient emailClient;
    private final AuthPolicyProperties policyProperties;

    @Override
    public void deliver(String normalizedEmail, OtpPurpose purpose, String oneTimeCode) {
        String subject =
                purpose == OtpPurpose.PASSWORD_RESET
                        ? "SciGraphRAG password reset"
                        : "SciGraphRAG email verification";
        String text =
                (purpose == OtpPurpose.PASSWORD_RESET
                                ? "Your SciGraphRAG password reset code is "
                                : "Your SciGraphRAG verification code is ")
                        + oneTimeCode
                        + ". It expires in "
                        + policyProperties.otpLifetime().toMinutes()
                        + " minutes.";
        emailClient.send(normalizedEmail, subject, text, null);
    }
}
