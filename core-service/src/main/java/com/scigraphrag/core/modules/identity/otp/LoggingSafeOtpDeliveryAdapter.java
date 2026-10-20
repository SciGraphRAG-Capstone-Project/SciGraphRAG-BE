package com.scigraphrag.core.modules.identity.otp;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Safe default adapter; production wiring replaces this with an approved provider adapter. */
@Component
@Profile("!prod & !local")
public final class LoggingSafeOtpDeliveryAdapter implements OtpDeliveryPort {
    @Override
    public void deliver(String normalizedEmail, OtpPurpose purpose, String oneTimeCode) {
        // Deliberately empty: delivery is external and the secret must never enter logs.
    }
}
