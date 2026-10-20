package com.scigraphrag.core.modules.identity.repository;

import com.scigraphrag.core.modules.identity.entity.EmailVerificationOtpEntity;
import com.scigraphrag.core.modules.identity.enums.OtpStatus;
import com.scigraphrag.core.modules.identity.otp.OtpPurpose;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface EmailVerificationOtpJpaRepository
        extends JpaRepository<EmailVerificationOtpEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<EmailVerificationOtpEntity> findByNormalizedEmailAndPurposeAndStatus(
            String normalizedEmail, OtpPurpose purpose, OtpStatus status);
}
