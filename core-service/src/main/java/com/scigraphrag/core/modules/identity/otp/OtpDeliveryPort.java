package com.scigraphrag.core.modules.identity.otp;

/** Delivery boundary; implementations must never log or expose the OTP. */
public interface OtpDeliveryPort {
    void deliver(String normalizedEmail, OtpPurpose purpose, String oneTimeCode);
}
