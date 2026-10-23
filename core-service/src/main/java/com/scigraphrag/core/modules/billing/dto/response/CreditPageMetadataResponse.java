package com.scigraphrag.core.modules.billing.dto.response;

public record CreditPageMetadataResponse(
        int number, int size, long totalElements, int totalPages) {}
