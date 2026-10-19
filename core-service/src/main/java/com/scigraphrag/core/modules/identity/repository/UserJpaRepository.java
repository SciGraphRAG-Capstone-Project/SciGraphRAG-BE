package com.scigraphrag.core.modules.identity.repository;

import com.scigraphrag.core.modules.identity.entity.UserEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserJpaRepository extends JpaRepository<UserEntity, UUID> {
    Optional<UserEntity> findByNormalizedEmail(String normalizedEmail);
}
