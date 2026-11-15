package com.scigraphrag.core.modules.identity.dto.response;

public record PageMetadataResponse(
        int page, int size, long totalElements, int totalPages, boolean first, boolean last) {}
