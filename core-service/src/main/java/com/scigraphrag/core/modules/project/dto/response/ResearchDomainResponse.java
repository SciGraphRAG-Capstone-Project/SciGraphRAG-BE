package com.scigraphrag.core.modules.project.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.scigraphrag.core.modules.project.enums.DomainStatus;
import java.util.List;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ResearchDomainResponse(
        UUID id,
        UUID parentId,
        String code,
        String name,
        String description,
        DomainStatus status,
        int displayOrder,
        int level,
        List<ResearchDomainResponse> children) {}
