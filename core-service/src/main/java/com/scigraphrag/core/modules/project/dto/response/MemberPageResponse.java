package com.scigraphrag.core.modules.project.dto.response;

import java.util.List;

public record MemberPageResponse(
        List<ProjectMembershipResponse> items, PageMetadataResponse page) {}
