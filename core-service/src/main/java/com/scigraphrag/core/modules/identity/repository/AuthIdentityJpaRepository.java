package com.scigraphrag.core.modules.identity.repository;

import com.scigraphrag.core.modules.identity.entity.AuthIdentityEntity;
import com.scigraphrag.core.modules.identity.enums.AuthProvider;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AuthIdentityJpaRepository extends JpaRepository<AuthIdentityEntity, UUID> {
    Optional<AuthIdentityEntity> findByProviderAndProviderSubject(
            AuthProvider provider, String providerSubject);

    boolean existsByUserIdAndProvider(UUID userId, AuthProvider provider);
}
