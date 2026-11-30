package com.scigraphrag.core.modules.project.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record ImportOntologyTypesRequest(
        @NotNull @Valid List<TypeInput> entityTypes,
        @NotNull @Valid List<TypeInput> relationTypes) {
    public record TypeInput(
            @NotBlank @Size(max = 200) String name, @Size(max = 2000) String description) {}
}
