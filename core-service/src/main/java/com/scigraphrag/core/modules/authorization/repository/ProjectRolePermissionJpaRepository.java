package com.scigraphrag.core.modules.authorization.repository;

import com.scigraphrag.core.modules.authorization.entity.ProjectRolePermissionEntity;
import com.scigraphrag.core.modules.authorization.entity.ProjectRolePermissionId;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProjectRolePermissionJpaRepository
        extends JpaRepository<ProjectRolePermissionEntity, ProjectRolePermissionId> {
    List<ProjectRolePermissionEntity> findAllByRole(ProjectRole role);

    List<ProjectRolePermissionEntity> findAll();
}
