package com.scigraphrag.core.modules.billing.dto.response;

import java.util.List;

public record CreditLedgerPageResponse(
        List<CreditLedgerEntryResponse> items, CreditPageMetadataResponse page) {}
