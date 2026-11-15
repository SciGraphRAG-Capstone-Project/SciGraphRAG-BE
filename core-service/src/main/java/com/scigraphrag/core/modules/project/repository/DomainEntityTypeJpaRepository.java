package com.scigraphrag.core.modules.project.repository;

import com.scigraphrag.core.modules.project.entity.DomainEntityTypeEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DomainEntityTypeJpaRepository extends JpaRepository<DomainEntityTypeEntity, UUID> {
    List<DomainEntityTypeEntity> findAllByResearchDomainIdAndReleaseVersionOrderByCodeAsc(
            UUID researchDomainId, String releaseVersion);

    Optional<DomainEntityTypeEntity>
            findTopByResearchDomainIdOrderByCreatedAtDescReleaseVersionDesc(UUID researchDomainId);

    void deleteAllByResearchDomainIdAndReleaseVersion(UUID researchDomainId, String releaseVersion);
}
