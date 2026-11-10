package com.scigraphrag.core.modules.project.dto.request;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record CreateOwnershipTransferRequest(@NotNull UUID targetMemberId) {}
