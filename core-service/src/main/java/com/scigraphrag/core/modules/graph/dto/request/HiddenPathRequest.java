package com.scigraphrag.core.modules.graph.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record HiddenPathRequest(
        @NotNull UUID sourceEntityId,
        @NotNull UUID targetEntityId,
        @NotNull @Min(1) Integer maxHops,
        @Size(max = 1000) String cursor) {}
