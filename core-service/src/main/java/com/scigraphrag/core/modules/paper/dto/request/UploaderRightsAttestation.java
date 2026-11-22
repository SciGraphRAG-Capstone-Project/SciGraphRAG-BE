package com.scigraphrag.core.modules.paper.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record UploaderRightsAttestation(
        @NotBlank String statementVersion,
        @NotNull Boolean accepted,
        @NotBlank String requestedAccessLevel) {}
