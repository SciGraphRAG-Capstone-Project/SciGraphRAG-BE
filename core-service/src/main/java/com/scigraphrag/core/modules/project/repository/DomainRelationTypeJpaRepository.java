package com.scigraphrag.core.modules.project.repository;

import com.scigraphrag.core.modules.project.entity.DomainRelationTypeEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DomainRelationTypeJpaRepository
        extends JpaRepository<DomainRelationTypeEntity, UUID> {
    List<DomainRelationTypeEntity> findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(
            UUID researchDomainId, String releaseVersion);

    Optional<DomainRelationTypeEntity>
            findTopByResearchDomainIdOrderByCreatedAtDescReleaseVersionDesc(UUID researchDomainId);

    void deleteAllByResearchDomainIdAndReleaseVersion(UUID researchDomainId, String releaseVersion);
}
