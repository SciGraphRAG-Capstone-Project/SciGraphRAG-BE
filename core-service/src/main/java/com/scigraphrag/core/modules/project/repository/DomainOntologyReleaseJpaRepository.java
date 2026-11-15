package com.scigraphrag.core.modules.project.repository;

import com.scigraphrag.core.modules.project.entity.DomainOntologyReleaseEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DomainOntologyReleaseJpaRepository
        extends JpaRepository<DomainOntologyReleaseEntity, UUID> {
    Optional<DomainOntologyReleaseEntity> findByResearchDomainIdAndReleaseVersion(
            UUID researchDomainId, String releaseVersion);

    List<DomainOntologyReleaseEntity>
            findAllByResearchDomainIdOrderByCreatedAtDescReleaseVersionDesc(UUID researchDomainId);
}
