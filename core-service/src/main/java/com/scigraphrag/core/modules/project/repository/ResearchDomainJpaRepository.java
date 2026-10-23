package com.scigraphrag.core.modules.project.repository;

import com.scigraphrag.core.modules.project.entity.ResearchDomainEntity;
import com.scigraphrag.core.modules.project.enums.DomainStatus;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ResearchDomainJpaRepository extends JpaRepository<ResearchDomainEntity, UUID> {
    List<ResearchDomainEntity> findAllByStatusOrderByDisplayOrderAscNameAsc(DomainStatus status);
}
