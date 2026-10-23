package com.scigraphrag.core.modules.audit.repository;

import com.scigraphrag.core.modules.audit.entity.AuditEventEntity;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AuditEventJpaRepository extends JpaRepository<AuditEventEntity, UUID> {}
