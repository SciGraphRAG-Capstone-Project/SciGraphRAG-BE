package com.scigraphrag.core.modules.audit.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.dto.response.AuditEventPageResponse;
import com.scigraphrag.core.modules.audit.dto.response.AuditEventResponse;
import com.scigraphrag.core.modules.audit.entity.AuditEventEntity;
import com.scigraphrag.core.modules.audit.repository.AuditEventJpaRepository;
import com.scigraphrag.core.modules.audit.service.AdminAuditService;
import com.scigraphrag.core.modules.authorization.service.SystemAuthorizationService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AdminAuditServiceImpl implements AdminAuditService {
    private final SystemAuthorizationService authorization;
    private final AuditEventJpaRepository repository;

    @Override
    @Transactional(readOnly = true)
    public AuditEventPageResponse list(
            UUID actorUserId, int page, int size, String action, String targetType, UUID targetId) {
        authorization.requireAdministrator(actorUserId);
        if (page < 0 || size < 1 || size > 100) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Page must be non-negative and size must be between 1 and 100");
        }
        Page<AuditEventEntity> result =
                repository.search(
                        normalize(action),
                        normalize(targetType),
                        targetId,
                        PageRequest.of(
                                page,
                                size,
                                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))));
        return new AuditEventPageResponse(
                result.getContent().stream().map(AdminAuditServiceImpl::toResponse).toList(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements(),
                result.getTotalPages(),
                result.isFirst(),
                result.isLast());
    }

    private static AuditEventResponse toResponse(AuditEventEntity event) {
        return new AuditEventResponse(
                event.getId(),
                event.getActorUserId(),
                event.getActorMemberId(),
                event.getProjectId(),
                event.getAction(),
                event.getTargetType(),
                event.getTargetId(),
                event.getReason(),
                event.getCreatedAt());
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
