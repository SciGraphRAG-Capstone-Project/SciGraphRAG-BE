package com.scigraphrag.core.modules.project.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record TopicProfileResponse(
        UUID id,
        UUID projectId,
        int versionNumber,
        UUID researchDomainId,
        List<DomainPathItemResponse> domainPath,
        String topicName,
        String scopeDescription,
        List<String> inclusionCriteria,
        List<String> exclusionCriteria,
        List<String> keywords,
        boolean active,
        String contentHash,
        UUID createdByMemberId,
        Instant createdAt,
        Instant supersededAt) {}
