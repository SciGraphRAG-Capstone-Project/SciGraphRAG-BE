package com.scigraphrag.core.modules.project.repository;

import com.scigraphrag.core.modules.project.entity.DomainOntologyReleaseEntity;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DomainOntologyReleaseJpaRepository
        extends JpaRepository<DomainOntologyReleaseEntity, UUID> {
    Optional<DomainOntologyReleaseEntity> findByResearchDomainIdAndReleaseVersion(
            UUID researchDomainId, String releaseVersion);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "select release from DomainOntologyReleaseEntity release where release.researchDomainId = :domainId and release.releaseVersion = :version")
    Optional<DomainOntologyReleaseEntity> lockByDomainAndVersion(
            @Param("domainId") UUID domainId, @Param("version") String version);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "select release from DomainOntologyReleaseEntity release where release.researchDomainId = :domainId order by release.createdAt desc, release.releaseVersion desc")
    List<DomainOntologyReleaseEntity> lockAllByDomain(@Param("domainId") UUID domainId);

    List<DomainOntologyReleaseEntity>
            findAllByResearchDomainIdOrderByCreatedAtDescReleaseVersionDesc(UUID researchDomainId);
}
