package com.scigraphrag.core.modules.identity.dto.response;

import java.util.List;

public record UserPageResponse(List<UserResponse> items, PageMetadataResponse page) {}
