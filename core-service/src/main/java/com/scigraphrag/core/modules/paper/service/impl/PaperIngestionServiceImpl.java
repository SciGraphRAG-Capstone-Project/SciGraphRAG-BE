package com.scigraphrag.core.modules.paper.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.papersource.ArxivPdfDownloader;
import com.scigraphrag.core.integration.papersource.ArxivPdfRightsVerifier;
import com.scigraphrag.core.integration.papersource.PaperSourceTransientException;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.enums.PaperIngestionMethod;
import com.scigraphrag.core.modules.paper.repository.PaperJpaRepository;
import com.scigraphrag.core.modules.paper.service.PaperFinalizationService;
import com.scigraphrag.core.modules.paper.service.PaperFinalizationService.PaperInput;
import com.scigraphrag.core.modules.paper.service.PaperImportReference;
import com.scigraphrag.core.modules.paper.service.PaperIngestionCheckpoint;
import com.scigraphrag.core.modules.paper.service.PaperIngestionService;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort.PaperSourceRecord;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PaperIngestionServiceImpl implements PaperIngestionService {
    private final IdentityDirectoryService identities;
    private final ProjectService projects;
    private final PaperSourcePort source;
    private final ArxivPdfRightsVerifier rights;
    private final ArxivPdfDownloader downloader;
    private final PaperFinalizationService finalization;
    private final PaperJpaRepository papers;

    @Override
    public IngestionResult upload(
            UUID actorUserId,
            UUID projectId,
            String idempotencyKey,
            String originalFilename,
            InputStream file)
            throws IOException {
        requireAccess(actorUserId, projectId);
        PaperInput input =
                new PaperInput(
                        projectId,
                        actorUserId,
                        titleFromFilename(originalFilename),
                        null,
                        null,
                        null,
                        null,
                        PaperIngestionMethod.UPLOAD_PDF.name(),
                        "upload:" + idempotencyKey,
                        "UPLOAD",
                        "UPLOAD",
                        "DOWNLOAD_ALLOWED",
                        "PROJECT_UPLOAD",
                        null,
                        idempotencyKey);
        var finalized = finalizePaperWithOutcome(input, file, PaperIngestionCheckpoint.NONE);
        return result(
                projectId,
                idempotencyKey,
                PaperIngestionMethod.UPLOAD_PDF,
                finalized.paperId(),
                finalized.outcome());
    }

    private static String titleFromFilename(String originalFilename) {
        if (originalFilename == null || originalFilename.isBlank()) return "Uploaded paper";
        String normalizedPath = originalFilename.replace('\\', '/');
        String name = normalizedPath.substring(normalizedPath.lastIndexOf('/') + 1);
        name = name.replaceFirst("(?i)\\.pdf$", "");
        name = name.replaceAll("[\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        if (name.isBlank()) return "Uploaded paper";
        return name.length() > 2000 ? name.substring(0, 2000) : name;
    }

    @Override
    public IngestionResult importPaper(
            UUID actorUserId,
            UUID projectId,
            String idempotencyKey,
            PaperIngestionMethod method,
            String reference)
            throws IOException {
        return importPaper(
                actorUserId,
                projectId,
                idempotencyKey,
                method,
                reference,
                PaperIngestionCheckpoint.NONE);
    }

    @Override
    public IngestionResult importPaper(
            UUID actorUserId,
            UUID projectId,
            String idempotencyKey,
            PaperIngestionMethod method,
            String reference,
            PaperIngestionCheckpoint checkpoint)
            throws IOException {
        requireAccess(actorUserId, projectId);
        PaperImportReference selected;
        try {
            selected = new PaperImportReference(method, reference);
        } catch (IllegalArgumentException invalid) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    ErrorCode.VALIDATION_ERROR,
                    "Invalid Paper import reference");
        }
        PaperSourceRecord paper;
        try {
            checkpoint.check(PaperIngestionCheckpoint.Stage.BEFORE_FETCH);
            paper =
                    source.resolve(selected)
                            .orElseThrow(
                                    () ->
                                            new ApiException(
                                                    HttpStatus.UNPROCESSABLE_CONTENT,
                                                    ErrorCode.UNSUPPORTED_SOURCE,
                                                    "Paper source unavailable"));
        } catch (PaperSourceTransientException unavailable) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    ErrorCode.SOURCE_RETRIEVAL_FAILED,
                    "Paper source temporarily unavailable");
        }
        if ((method == PaperIngestionMethod.DOI
                        && !selected.reference().equalsIgnoreCase(paper.doi()))
                || (method == PaperIngestionMethod.ARXIV_ID
                        && !selected.reference().equalsIgnoreCase(paper.arxivId()))
                || (method == PaperIngestionMethod.SEARCH_CANDIDATE
                        && !selected.reference().equals(paper.providerId()))) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    ErrorCode.UNSUPPORTED_SOURCE,
                    "Paper source identifier mismatch");
        }
        ArxivPdfRightsVerifier.AllowedPdf allowed;
        try {
            allowed =
                    rights.verify(paper)
                            .orElseThrow(
                                    () ->
                                            new ApiException(
                                                    HttpStatus.UNPROCESSABLE_CONTENT,
                                                    ErrorCode.UNSUPPORTED_SOURCE,
                                                    "Approved Paper full text unavailable"));
        } catch (PaperSourceTransientException unavailable) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    ErrorCode.SOURCE_RETRIEVAL_FAILED,
                    "Paper rights source temporarily unavailable");
        }
        PaperInput input =
                new PaperInput(
                        projectId,
                        actorUserId,
                        paper.title(),
                        paper.doi(),
                        paper.arxivId(),
                        "SEMANTIC_SCHOLAR",
                        paper.providerId(),
                        method.name(),
                        selected.reference(),
                        "SEMANTIC_SCHOLAR",
                        allowed.url().toString(),
                        "DOWNLOAD_ALLOWED",
                        allowed.license(),
                        null,
                        idempotencyKey,
                        allowed.arxivVersion(),
                        allowed.license(),
                        allowed.licenseUrl(),
                        "ARXIV_CC_BY_CC0_V1",
                        paper.publicationYear());
        InputStream pdf;
        try {
            pdf = downloader.open(allowed);
        } catch (IOException unavailable) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    ErrorCode.SOURCE_RETRIEVAL_FAILED,
                    "Approved Paper PDF temporarily unavailable");
        }
        PaperFinalizationService.FinalizationResult finalized;
        try (pdf) {
            finalized = finalizePaperWithOutcome(input, pdf, checkpoint);
        }
        return result(projectId, idempotencyKey, method, finalized.paperId(), finalized.outcome());
    }

    private IngestionResult result(
            UUID projectId,
            String idempotencyKey,
            PaperIngestionMethod method,
            UUID paperId,
            String outcome) {
        UUID runId = papers.findRunId(projectId, idempotencyKey);
        if (runId == null) throw new IllegalStateException("Paper ingestion run missing");
        return new IngestionResult(runId, paperId, method, "READY", outcome);
    }

    private PaperFinalizationService.FinalizationResult finalizePaperWithOutcome(
            PaperInput input, InputStream content, PaperIngestionCheckpoint checkpoint)
            throws IOException {
        try {
            return checkpoint == PaperIngestionCheckpoint.NONE
                    ? finalization.finalizePaperWithOutcome(input, content)
                    : finalization.finalizePaperWithOutcome(input, content, checkpoint);
        } catch (IllegalArgumentException invalid) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    ErrorCode.PDF_UNREADABLE,
                    "Paper full text or metadata is invalid");
        } catch (IllegalStateException conflict) {
            if ("Idempotency key conflict".equals(conflict.getMessage())
                    || "Strong identifier conflict".equals(conflict.getMessage())) {
                throw new ApiException(
                        HttpStatus.CONFLICT, ErrorCode.IDEMPOTENCY_CONFLICT, conflict.getMessage());
            }
            throw conflict;
        }
    }

    private void requireAccess(UUID actorUserId, UUID projectId) {
        if (!identities.isActive(actorUserId))
            throw new ApiException(
                    HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, "Active account required");
        var project = projects.getProject(actorUserId, projectId);
        if (project.status() != ProjectStatus.ACTIVE
                || project.currentMembership() == null
                || !project.currentMembership()
                        .effectivePermissions()
                        .contains(ProjectPermissionCode.PAPER_INGEST.code())) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    ErrorCode.PERMISSION_DENIED,
                    "PAPER_INGEST access required on ACTIVE Project");
        }
    }
}
