package com.scigraphrag.core.modules.project.dto.response;

import java.util.UUID;

public record DomainPathItemResponse(UUID id, String code, String name, int level) {}
