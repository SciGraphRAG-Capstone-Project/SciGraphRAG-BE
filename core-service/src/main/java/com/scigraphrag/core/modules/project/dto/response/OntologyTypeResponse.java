package com.scigraphrag.core.modules.project.dto.response;

import com.scigraphrag.core.modules.project.enums.DomainStatus;
import java.util.UUID;

public record OntologyTypeResponse(
        UUID id, String code, String name, String description, DomainStatus status) {}
