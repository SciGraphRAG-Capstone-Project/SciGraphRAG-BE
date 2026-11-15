package com.scigraphrag.core.modules.project.dto.request;

import com.scigraphrag.core.modules.project.enums.DomainStatus;
import jakarta.validation.constraints.NotNull;

public record UpdateDomainStatusRequest(@NotNull DomainStatus status) {}
