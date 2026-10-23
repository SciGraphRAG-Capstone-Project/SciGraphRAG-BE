package com.scigraphrag.core.modules.project.dto.response;

public record PageMetadataResponse(
        int page, int size, long totalElements, int totalPages, boolean first, boolean last) {}
