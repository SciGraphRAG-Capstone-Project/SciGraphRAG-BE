package com.scigraphrag.core.modules.audit.repository;

import com.scigraphrag.core.modules.audit.entity.AuditEventEntity;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuditEventJpaRepository extends JpaRepository<AuditEventEntity, UUID> {
    @Query(
            """
            select event from AuditEventEntity event
            where (:action is null or event.action = :action)
              and (:targetType is null or event.targetType = :targetType)
              and (:targetId is null or event.targetId = :targetId)
            """)
    Page<AuditEventEntity> search(
            @Param("action") String action,
            @Param("targetType") String targetType,
            @Param("targetId") UUID targetId,
            Pageable pageable);
}
