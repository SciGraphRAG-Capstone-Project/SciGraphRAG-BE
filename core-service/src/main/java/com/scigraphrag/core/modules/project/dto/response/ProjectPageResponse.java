package com.scigraphrag.core.modules.project.dto.response;

import java.util.List;

public record ProjectPageResponse(List<ProjectResponse> items, PageMetadataResponse page) {}
