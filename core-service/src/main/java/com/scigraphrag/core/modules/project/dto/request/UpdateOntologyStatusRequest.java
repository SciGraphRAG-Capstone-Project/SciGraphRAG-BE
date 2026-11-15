package com.scigraphrag.core.modules.project.dto.request;

import com.scigraphrag.core.modules.project.enums.OntologyReleaseStatus;
import jakarta.validation.constraints.NotNull;

public record UpdateOntologyStatusRequest(@NotNull OntologyReleaseStatus status) {}
