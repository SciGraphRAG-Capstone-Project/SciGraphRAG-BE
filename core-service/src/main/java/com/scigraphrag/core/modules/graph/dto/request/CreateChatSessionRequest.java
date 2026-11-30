package com.scigraphrag.core.modules.graph.dto.request;

import jakarta.validation.constraints.Size;

public record CreateChatSessionRequest(@Size(max = 300) String title) {}
