package com.scigraphrag.core.modules.identity.repository;

import com.scigraphrag.core.modules.identity.entity.UserEntity;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserJpaRepository extends JpaRepository<UserEntity, UUID> {
    Optional<UserEntity> findByNormalizedEmail(String normalizedEmail);

    Page<UserEntity> findAllBySoftDeletedAtIsNull(Pageable pageable);

    Page<UserEntity> findAllBySoftDeletedAtIsNullAndStatus(UserStatus status, Pageable pageable);

    Page<UserEntity> findAllBySoftDeletedAtIsNotNull(Pageable pageable);
}
