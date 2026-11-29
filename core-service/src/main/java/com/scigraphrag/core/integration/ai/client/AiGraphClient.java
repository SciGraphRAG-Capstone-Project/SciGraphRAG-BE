package com.scigraphrag.core.integration.ai.client;

import com.scigraphrag.core.integration.ai.config.AiApiFeignConfiguration;
import com.scigraphrag.core.integration.ai.dto.AiGraphDtos.*;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@FeignClient(
        name = "ai-api",
        url = "${core.ai.base-url}",
        configuration = AiApiFeignConfiguration.class)
public interface AiGraphClient {
    @PostMapping("/internal/v1/graph/query")
    Envelope query(@RequestBody GraphQueryRequest request);

    @PostMapping("/internal/v1/graph/evidence")
    Envelope evidence(@RequestBody EvidenceRequest request);

    @PostMapping("/internal/v1/graph/qa")
    Envelope qa(@RequestBody QaRequest request);

    @PostMapping("/internal/v1/graph/hidden-paths")
    Envelope hiddenPaths(@RequestBody HiddenPathRequest request);

    @PostMapping("/internal/v1/graph/hidden-paths/overview")
    Envelope hiddenPathOverview(@RequestBody HiddenPathOverviewRequest request);

    @PostMapping("/internal/v1/graph/assertions/search")
    Envelope assertions(@RequestBody AssertionSearchRequest request);

    @PostMapping("/internal/v1/graph/curation-actions")
    Envelope curate(@RequestBody CurationRequest request);

    @PostMapping("/internal/v1/graph/findings/validate")
    Envelope validateFinding(@RequestBody FindingValidityRequest request);
}
