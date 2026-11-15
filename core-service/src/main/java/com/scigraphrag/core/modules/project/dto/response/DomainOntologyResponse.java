package com.scigraphrag.core.modules.project.dto.response;

import com.scigraphrag.core.modules.project.enums.OntologyReleaseStatus;
import java.util.List;
import java.util.UUID;

public record DomainOntologyResponse(
        UUID domainId,
        String releaseVersion,
        OntologyReleaseStatus releaseStatus,
        List<OntologyTypeResponse> entityTypes,
        List<OntologyTypeResponse> relationTypes) {}
