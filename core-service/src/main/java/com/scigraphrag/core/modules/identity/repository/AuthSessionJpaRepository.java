package com.scigraphrag.core.modules.identity.repository;

import com.scigraphrag.core.modules.identity.entity.AuthSessionEntity;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuthSessionJpaRepository extends JpaRepository<AuthSessionEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from AuthSessionEntity s where s.refreshTokenHash = :digest")
    Optional<AuthSessionEntity> findByDigestForUpdate(@Param("digest") String digest);

    @Modifying
    @Query(
            "update AuthSessionEntity s set s.revokedAt = :now where s.refreshTokenHash = :digest and s.revokedAt is null")
    int revokeByDigest(@Param("digest") String digest, @Param("now") Instant now);

    @Modifying
    @Query(
            "update AuthSessionEntity s set s.revokedAt = :now where s.familyId = :familyId and s.revokedAt is null")
    int revokeFamily(@Param("familyId") UUID familyId, @Param("now") Instant now);

    @Modifying
    @Query(
            "update AuthSessionEntity s set s.revokedAt = :now where s.user.id = :userId and s.revokedAt is null")
    int revokeUser(@Param("userId") UUID userId, @Param("now") Instant now);
}
