package com.scigraphrag.core.modules.project.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record CreateOntologyReleaseRequest(
        @NotBlank @Size(max = 100) String releaseVersion,
        @NotNull @Valid List<OntologyTypeInput> entityTypes,
        @NotNull @Valid List<OntologyTypeInput> relationTypes) {}
