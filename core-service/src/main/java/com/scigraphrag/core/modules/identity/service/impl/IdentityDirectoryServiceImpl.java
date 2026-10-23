package com.scigraphrag.core.modules.identity.service.impl;

import com.scigraphrag.core.modules.identity.entity.UserEntity;
import com.scigraphrag.core.modules.identity.repository.UserJpaRepository;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class IdentityDirectoryServiceImpl implements IdentityDirectoryService {
    private final UserJpaRepository users;

    @Override
    @Transactional(readOnly = true)
    public Optional<UserAccount> findByNormalizedEmail(String normalizedEmail) {
        return users.findByNormalizedEmail(normalizedEmail).map(this::view);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UserAccount> findById(UUID userId) {
        return users.findById(userId).map(this::view);
    }

    private UserAccount view(UserEntity user) {
        return new UserAccount(
                user.getId(),
                user.getNormalizedEmail(),
                user.getDisplayName(),
                user.getStatus(),
                user.getSystemRole());
    }
}
