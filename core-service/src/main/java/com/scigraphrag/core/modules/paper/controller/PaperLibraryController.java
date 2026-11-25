package com.scigraphrag.core.modules.paper.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.paper.service.PaperLibraryService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequiredArgsConstructor
public class PaperLibraryController {
    private final PaperLibraryService service;

    @GetMapping("/api/v1/projects/{projectId}/papers")
    public ApiResponse<PaperLibraryService.Page> list(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(required = false) @Size(min = 1, max = 200) String query,
            @RequestParam(required = false) @Min(1000) @Max(3000) Integer publicationYear,
            @RequestParam(required = false) @Pattern(regexp = "UPLOAD|SEMANTIC_SCHOLAR") String source,
            @RequestParam(required = false) @Pattern(regexp = "READY|PARTIAL|FAILED") String status,
            @RequestParam(required = false) Boolean hasWarning,
            @RequestParam(defaultValue = "ADDED_AT")
                    @Pattern(regexp = "ADDED_AT|TITLE|PUBLICATION_YEAR|SOURCE|STATUS") String sortBy,
            @RequestParam(defaultValue = "DESC") @Pattern(regexp = "ASC|DESC") String sortDirection) {
        return ApiResponse.of(
                200,
                "Project Papers retrieved",
                service.list(
                        actorId,
                        projectId,
                        page,
                        size,
                        new PaperLibraryService.Filter(
                                query,
                                publicationYear,
                                source,
                                status,
                                hasWarning,
                                sortBy,
                                sortDirection)));
    }

    @GetMapping("/api/v1/projects/{projectId}/papers/{paperId}")
    public ApiResponse<PaperLibraryService.Paper> get(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @PathVariable UUID paperId) {
        return ApiResponse.of(200, "Paper retrieved", service.get(actorId, projectId, paperId));
    }

    @DeleteMapping("/api/v1/projects/{projectId}/papers/{paperId}")
    public ApiResponse<PaperLibraryService.Paper> unlink(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @PathVariable UUID paperId) {
        return ApiResponse.of(200, "Paper unlinked", service.unlink(actorId, projectId, paperId));
    }

    @GetMapping("/api/v1/projects/{projectId}/papers/{paperId}/content/preview")
    public ResponseEntity<byte[]> preview(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @PathVariable UUID paperId) {
        return content(actorId, projectId, paperId, false);
    }

    @GetMapping("/api/v1/projects/{projectId}/papers/{paperId}/content/download")
    public ResponseEntity<byte[]> download(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @PathVariable UUID paperId) {
        return content(actorId, projectId, paperId, true);
    }

    private ResponseEntity<byte[]> content(
            UUID actorId, UUID projectId, UUID paperId, boolean download) {
        byte[] bytes = service.content(actorId, projectId, paperId, download);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        (download ? "attachment" : "inline")
                                + "; filename=\"paper-"
                                + paperId
                                + ".pdf\"")
                .body(bytes);
    }
}
