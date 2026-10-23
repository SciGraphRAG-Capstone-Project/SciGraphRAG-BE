package com.scigraphrag.core.modules.project.repository;

import com.scigraphrag.core.modules.project.entity.ProjectTopicProfileEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProjectTopicProfileJpaRepository
        extends JpaRepository<ProjectTopicProfileEntity, UUID> {
    List<ProjectTopicProfileEntity> findAllByProjectIdOrderByVersionNumberDesc(UUID projectId);

    Optional<ProjectTopicProfileEntity> findByIdAndProjectId(UUID id, UUID projectId);

    Optional<ProjectTopicProfileEntity> findFirstByProjectIdOrderByVersionNumberDesc(
            UUID projectId);
}
