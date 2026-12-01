package com.scigraphrag.core.modules.paper.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.papersource.ArxivPdfRightsVerifier;
import com.scigraphrag.core.integration.papersource.PaperSourceTransientException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.entity.PaperEntity;
import com.scigraphrag.core.modules.paper.entity.PaperSourceEntity;
import com.scigraphrag.core.modules.paper.entity.ProjectPaperEntity;
import com.scigraphrag.core.modules.paper.repository.PaperLibraryRepository;
import com.scigraphrag.core.modules.paper.service.PaperLibraryService;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort.PaperSourceRecord;
import com.scigraphrag.core.modules.paper.service.port.PaperStoragePort;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PaperLibraryServiceImpl implements PaperLibraryService {
    private static final int MAX_CONTENT_BYTES = 50 * 1024 * 1024;
    private final ProjectService projects;
    private final IdentityDirectoryService identities;
    private final PaperLibraryRepository library;
    private final AuditService audit;
    private final PaperStoragePort storage;
    private final ArxivPdfRightsVerifier rights;

    @Override
    @Transactional(readOnly = true)
    public Page list(UUID actorId, UUID projectId, int page, int size, Filter filter) {
        requireAccess(actorId, projectId, false);
        long total = library.count(projectId, filter);
        int totalPages = (int) ((total + size - 1) / size);
        return new Page(
                library.list(projectId, page, size, filter).stream().map(this::entry).toList(),
                new PageMetadata(page, size, total, totalPages, page == 0, page >= totalPages - 1));
    }

    @Override
    @Transactional(readOnly = true)
    public Paper get(UUID actorId, UUID projectId, UUID paperId) {
        requireAccess(actorId, projectId, false);
        return requireEntry(projectId, paperId).paper();
    }

    @Override
    @Transactional
    public Paper unlink(UUID actorId, UUID projectId, UUID paperId) {
        // Serialize with ingestion commit through the same Project row lock.
        projects.requirePaperIngestAccessForUpdate(actorId, projectId);
        var member = requireAccess(actorId, projectId, true);
        Paper paper = requireEntry(projectId, paperId).paper();
        if (!library.unlink(projectId, paperId)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Paper is no longer linked");
        }
        audit.record(actorId, member.id(), projectId, "PAPER_UNLINKED", "PAPER", paperId, null);
        return paper;
    }

    @Override
    @Transactional(readOnly = true)
    public byte[] content(UUID actorId, UUID projectId, UUID paperId, boolean download) {
        var member = requireAccess(actorId, projectId, false);
        String permission = download ? "PAPER_CONTENT_DOWNLOAD" : "PAPER_CONTENT_VIEW";
        if (!member.effectivePermissions().contains(permission)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    ErrorCode.PERMISSION_DENIED,
                    "Required Paper content permission is missing");
        }
        Object[] row = library.find(projectId, paperId);
        if (row == null) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "Paper was not found in Project Library");
        }
        PaperSourceEntity persisted = (PaperSourceEntity) row[2];
        PaperEntity paper = (PaperEntity) row[1];
        var source =
                new ContentSource(
                        persisted.getFinalObjectKey(),
                        persisted.getSizeBytes(),
                        persisted.getSha256().trim(),
                        persisted.getMethod(),
                        persisted.getAccessLevel(),
                        persisted.getRightsBasis(),
                        null,
                        persisted.getFullTextSource(),
                        persisted.getSourceVersion(),
                        persisted.getLicenseId(),
                        persisted.getLicenseUrl(),
                        paper.getNormalizedArxivId());
        if (!policyAllows(source, download)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    ErrorCode.PERMISSION_DENIED,
                    "Paper source policy denies content access");
        }
        if (source.objectKey() == null
                || source.objectKey().isBlank()
                || source.sizeBytes() < 1
                || source.sizeBytes() > MAX_CONTENT_BYTES) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    ErrorCode.PERMISSION_DENIED,
                    "Paper content cannot be served safely");
        }
        try (var input = storage.read(source.objectKey())) {
            byte[] bytes = input.readNBytes((int) source.sizeBytes() + 1);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String actualHash = HexFormat.of().formatHex(digest.digest(bytes));
            if (bytes.length != source.sizeBytes() || !actualHash.equals(source.sha256())) {
                throw new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        ErrorCode.SOURCE_RETRIEVAL_FAILED,
                        "Paper content integrity check failed");
            }
            return bytes;
        } catch (IOException | RuntimeException failure) {
            if (failure instanceof ApiException api) throw api;
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    ErrorCode.SOURCE_RETRIEVAL_FAILED,
                    "Paper content is unavailable");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private boolean policyAllows(PaperLibraryService.ContentSource source, boolean download) {
        if ("UPLOAD_PDF".equals(source.method())) return true;
        if ("METADATA_ONLY".equals(source.accessLevel())
                || (download && !"DOWNLOAD_ALLOWED".equals(source.accessLevel()))
                || (!download
                        && !("PREVIEW_ONLY".equals(source.accessLevel())
                                || "DOWNLOAD_ALLOWED".equals(source.accessLevel())))) return false;
        if (source.arxivId() == null
                || source.fullTextSource() == null
                || source.sourceVersion() == null
                || source.licenseId() == null
                || source.licenseUrl() == null) return false;
        try {
            var current =
                    rights.verify(
                            new PaperSourceRecord(
                                    null,
                                    "Paper",
                                    null,
                                    source.arxivId(),
                                    null,
                                    source.fullTextSource(),
                                    source.licenseId()));
            return current.isPresent()
                    && source.sourceVersion().equals(current.get().arxivVersion())
                    && source.licenseId().equals(current.get().license())
                    && source.licenseUrl().equals(current.get().licenseUrl())
                    && source.fullTextSource().equals(current.get().url().toString());
        } catch (PaperSourceTransientException unavailable) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    ErrorCode.SOURCE_RETRIEVAL_FAILED,
                    "Paper rights source temporarily unavailable");
        }
    }

    private ProjectService.MembershipView requireAccess(
            UUID actorId, UUID projectId, boolean mutation) {
        if (!identities.isActive(actorId)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, ErrorCode.PERMISSION_DENIED, "Active account required");
        }
        var project = projects.getProject(actorId, projectId);
        if (project.status() != ProjectStatus.ACTIVE
                && (mutation || project.status() != ProjectStatus.ARCHIVED)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Project state does not allow Paper access");
        }
        var member = project.currentMembership();
        if (member == null
                || !member.effectivePermissions().contains("PROJECT_VIEW")
                || (mutation
                        && (member.role() != ProjectRole.OWNER
                                || !member.effectivePermissions().contains("PAPER_UNLINK")))) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    ErrorCode.PERMISSION_DENIED,
                    "Required Project permission is missing");
        }
        return member;
    }

    private Entry requireEntry(UUID projectId, UUID paperId) {
        Object[] row = library.find(projectId, paperId);
        if (row == null) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "Paper was not found in Project Library");
        }
        return entry(row);
    }

    private Entry entry(Object[] row) {
        ProjectPaperEntity occurrence = (ProjectPaperEntity) row[0];
        PaperEntity p = (PaperEntity) row[1];
        PaperSourceEntity s = (PaperSourceEntity) row[2];
        Paper paper =
                new Paper(
                        p.getId(),
                        p.getProjectId(),
                        "UPLOAD_PDF".equals(s.getMethod()) ? "UPLOAD" : "SEMANTIC_SCHOLAR",
                        p.getProvider(),
                        p.getNormalizedProviderId(),
                        p.getNormalizedDoi(),
                        p.getNormalizedArxivId(),
                        p.getCanonicalTitle(),
                        p.getContentSha256().trim(),
                        p.getAuthors(),
                        p.getPublicationYear(),
                        p.getVenue(),
                        p.getAbstractText(),
                        true,
                        p.getCreatedAt());
        Map<String, Object> metadata = new HashMap<>(p.getMetadataSnapshot());
        Provenance provenance =
                new Provenance(
                        s.getMethod(),
                        s.getMetadataSource(),
                        s.getFullTextSource(),
                        s.getSourceVersion(),
                        s.getRetrievedAt(),
                        s.getSha256().trim(),
                        s.getAccessLevel(),
                        s.getRightsBasis(),
                        s.getLicenseId(),
                        s.getLicenseUrl(),
                        s.getProviderPolicyVersion(),
                        s.getTermsCheckedAt(),
                        metadata,
                        s.getValidationSummary(),
                        s.getIngestionRunId());
        return new Entry(
                paper,
                occurrence.getStatus(),
                occurrence.isLinked(),
                provenance,
                occurrence.getCreatedAt());
    }
}
