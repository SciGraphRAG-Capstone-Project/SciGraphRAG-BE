package com.scigraphrag.core.modules.project.dto.response;

import java.util.List;

public record InvitationPageResponse(
        List<ProjectInvitationResponse> items, PageMetadataResponse page) {}
