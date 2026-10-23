package com.scigraphrag.core.modules.authorization.repository;

import com.scigraphrag.core.modules.authorization.entity.PermissionEntity;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PermissionJpaRepository extends JpaRepository<PermissionEntity, UUID> {
    List<PermissionEntity> findAllByActiveTrueOrderByCodeAsc();

    List<PermissionEntity> findAllByOrderByCodeAsc();

    List<PermissionEntity> findAllByCodeInAndActiveTrue(Collection<String> codes);
}
