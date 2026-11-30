package com.scigraphrag.core.modules.project.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.project.dto.request.CreateOntologyReleaseRequest;
import com.scigraphrag.core.modules.project.dto.request.CreateResearchDomainRequest;
import com.scigraphrag.core.modules.project.dto.request.ImportOntologyTypesRequest;
import com.scigraphrag.core.modules.project.dto.request.UpdateDomainStatusRequest;
import com.scigraphrag.core.modules.project.dto.request.UpdateOntologyStatusRequest;
import com.scigraphrag.core.modules.project.dto.request.UpdateResearchDomainRequest;
import com.scigraphrag.core.modules.project.dto.response.DomainOntologyResponse;
import com.scigraphrag.core.modules.project.dto.response.ResearchDomainResponse;
import com.scigraphrag.core.modules.project.mapper.ProjectMapper;
import com.scigraphrag.core.modules.project.service.DomainAdministrationService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/research-domains")
@RequiredArgsConstructor
@Validated
public class AdminDomainController {
    private final DomainAdministrationService service;
    private final ProjectMapper mapper;

    @GetMapping
    public ApiResponse<List<ResearchDomainResponse>> listDomains(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId) {
        return ApiResponse.of(
                200,
                "Research domains retrieved",
                mapper.toDomainResponses(service.listDomains(actorUserId)));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<ResearchDomainResponse>> createDomain(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @jakarta.validation.Valid @RequestBody CreateResearchDomainRequest request) {
        return ResponseEntity.status(201)
                .body(
                        ApiResponse.of(
                                201,
                                "Research domain created",
                                mapper.toResponse(
                                        service.createDomain(
                                                actorUserId,
                                                mapper.toDomainDraft(request),
                                                idempotencyKey))));
    }

    @PatchMapping("/{domainId}")
    public ApiResponse<ResearchDomainResponse> updateDomain(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID domainId,
            @jakarta.validation.Valid @RequestBody UpdateResearchDomainRequest request) {
        return ApiResponse.of(
                200,
                "Research domain updated",
                mapper.toResponse(
                        service.updateDomain(
                                actorUserId, domainId, mapper.toDomainDraft(request))));
    }

    @PatchMapping("/{domainId}/status")
    public ApiResponse<ResearchDomainResponse> changeDomainStatus(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID domainId,
            @jakarta.validation.Valid @RequestBody UpdateDomainStatusRequest request) {
        return ApiResponse.of(
                200,
                "Research domain status updated",
                mapper.toResponse(
                        service.changeDomainStatus(actorUserId, domainId, request.status())));
    }

    @GetMapping("/{domainId}/ontology")
    public ApiResponse<DomainOntologyResponse> getOntology(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID domainId,
            @RequestParam(required = false) @Size(min = 1, max = 100) String releaseVersion) {
        return ApiResponse.of(
                200,
                "Domain ontology retrieved",
                mapper.toResponse(service.getOntology(actorUserId, domainId, releaseVersion)));
    }

    @PostMapping("/{domainId}/ontology/releases")
    public ResponseEntity<ApiResponse<DomainOntologyResponse>> createRelease(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID domainId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @jakarta.validation.Valid @RequestBody CreateOntologyReleaseRequest request) {
        return ResponseEntity.status(201)
                .body(
                        ApiResponse.of(
                                201,
                                "Ontology draft created",
                                mapper.toResponse(
                                        service.createRelease(
                                                actorUserId,
                                                domainId,
                                                mapper.toOntologyDraft(request),
                                                idempotencyKey))));
    }

    @GetMapping("/{domainId}/ontology/releases")
    public ApiResponse<List<DomainOntologyResponse>> listReleases(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID domainId) {
        return ApiResponse.of(
                200,
                "Ontology releases retrieved",
                service.listReleases(actorUserId, domainId).stream()
                        .map(mapper::toResponse)
                        .toList());
    }

    @PutMapping("/{domainId}/ontology/{releaseVersion}")
    public ApiResponse<DomainOntologyResponse> updateDraftRelease(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID domainId,
            @PathVariable String releaseVersion,
            @jakarta.validation.Valid @RequestBody CreateOntologyReleaseRequest request) {
        return ApiResponse.of(
                200,
                "Ontology draft updated",
                mapper.toResponse(
                        service.updateDraftRelease(
                                actorUserId,
                                domainId,
                                releaseVersion,
                                mapper.toOntologyDraft(request))));
    }

    @PostMapping("/{domainId}/ontology/{releaseVersion}/import")
    public ApiResponse<DomainOntologyResponse> importTypes(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID domainId,
            @PathVariable String releaseVersion,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @jakarta.validation.Valid @RequestBody ImportOntologyTypesRequest request) {
        var draft =
                new DomainAdministrationService.ImportDraft(
                        request.entityTypes().stream()
                                .map(
                                        value ->
                                                new DomainAdministrationService.ImportTypeDraft(
                                                        value.name(), value.description()))
                                .toList(),
                        request.relationTypes().stream()
                                .map(
                                        value ->
                                                new DomainAdministrationService.ImportTypeDraft(
                                                        value.name(), value.description()))
                                .toList());
        return ApiResponse.of(
                200,
                "Ontology types imported",
                mapper.toResponse(
                        service.importTypes(
                                actorUserId, domainId, releaseVersion, draft, idempotencyKey)));
    }

    @PostMapping("/{domainId}/ontology/{releaseVersion}/publish")
    public ApiResponse<DomainOntologyResponse> publishRelease(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID domainId,
            @PathVariable String releaseVersion) {
        return ApiResponse.of(
                200,
                "Ontology release published",
                mapper.toResponse(service.publishRelease(actorUserId, domainId, releaseVersion)));
    }

    @PatchMapping("/{domainId}/ontology/{releaseVersion}/status")
    public ApiResponse<DomainOntologyResponse> changeReleaseStatus(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID domainId,
            @PathVariable String releaseVersion,
            @jakarta.validation.Valid @RequestBody UpdateOntologyStatusRequest request) {
        return ApiResponse.of(
                200,
                "Ontology release status updated",
                mapper.toResponse(
                        service.changeReleaseStatus(
                                actorUserId, domainId, releaseVersion, request.status())));
    }

    @DeleteMapping("/{domainId}/ontology/{releaseVersion}")
    public ResponseEntity<Void> deleteDraftRelease(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID domainId,
            @PathVariable String releaseVersion) {
        service.deleteDraftRelease(actorUserId, domainId, releaseVersion);
        return ResponseEntity.noContent().build();
    }
}
