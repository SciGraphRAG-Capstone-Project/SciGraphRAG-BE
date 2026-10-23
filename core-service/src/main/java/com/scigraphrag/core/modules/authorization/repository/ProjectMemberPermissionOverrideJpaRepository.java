package com.scigraphrag.core.modules.authorization.repository;

import com.scigraphrag.core.modules.authorization.entity.ProjectMemberPermissionOverrideEntity;
import com.scigraphrag.core.modules.authorization.entity.ProjectMemberPermissionOverrideId;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProjectMemberPermissionOverrideJpaRepository
        extends JpaRepository<
                ProjectMemberPermissionOverrideEntity, ProjectMemberPermissionOverrideId> {
    List<ProjectMemberPermissionOverrideEntity> findAllByProjectMemberId(UUID projectMemberId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
            "delete from ProjectMemberPermissionOverrideEntity value where value.projectMemberId = :memberId")
    void deleteAllByProjectMemberId(@Param("memberId") UUID projectMemberId);
}
