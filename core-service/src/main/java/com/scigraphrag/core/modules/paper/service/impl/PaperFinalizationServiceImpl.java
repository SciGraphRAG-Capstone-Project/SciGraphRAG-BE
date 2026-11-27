package com.scigraphrag.core.modules.paper.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.enums.PaperIngestionMethod;
import com.scigraphrag.core.modules.paper.service.PaperCommitService;
import com.scigraphrag.core.modules.paper.service.PaperFinalizationService;
import com.scigraphrag.core.modules.paper.service.PaperFinalizationService.PaperInput;
import com.scigraphrag.core.modules.paper.service.PaperImportReference;
import com.scigraphrag.core.modules.paper.service.PaperIngestionCheckpoint;
import com.scigraphrag.core.modules.paper.service.port.PaperStoragePort;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PaperFinalizationServiceImpl implements PaperFinalizationService {
    private final ProjectService projects;
    private final IdentityDirectoryService identities;
    private final PaperCommitService commit;
    private final PaperStoragePort storage;

    @Override
    public UUID finalizePaper(PaperInput input, InputStream content) throws IOException {
        return finalizePaper(input, content, PaperIngestionCheckpoint.NONE);
    }

    @Override
    public UUID finalizePaper(
            PaperInput input, InputStream content, PaperIngestionCheckpoint checkpoint)
            throws IOException {
        PaperIngestionMethod method = requireInput(input);
        requireAccess(input);
        Path temporary = Files.createTempFile("paper-ingestion-", ".pdf");
        UUID runId = UUID.randomUUID();
        UUID paperId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        String staging =
                "projects/" + input.projectId() + "/ingestion/" + runId + "/staging/source.pdf";
        String finalKey =
                "projects/"
                        + input.projectId()
                        + "/papers/"
                        + paperId
                        + "/sources/"
                        + sourceId
                        + "/source.pdf";
        boolean finalWritten = false;
        try {
            MessageDigest digest = sha256();
            long size;
            try (var output = Files.newOutputStream(temporary);
                    var hashing = new DigestInputStream(content, digest)) {
                size = hashing.transferTo(output);
            }
            if (size == 0) throw new IllegalArgumentException("Empty Paper content");
            String hash = HexFormat.of().formatHex(digest.digest());
            checkpoint.check(PaperIngestionCheckpoint.Stage.BEFORE_STAGING);
            checkpoint.recordObjectIntent(staging, finalKey, hash, size);
            try (var stream = Files.newInputStream(temporary)) {
                storage.write(staging, stream, size, "application/pdf");
            }
            verifyStored(staging, hash);
            checkpoint.check(PaperIngestionCheckpoint.Stage.BEFORE_VALIDATION);
            String title = validateMachineReadable(temporary, method);
            PaperInput finalizedInput =
                    method == PaperIngestionMethod.UPLOAD_PDF ? input.withTitle(title) : input;
            String requestHash = requestHash(finalizedInput, hash);
            checkpoint.check(PaperIngestionCheckpoint.Stage.BEFORE_FINALIZATION);
            finalWritten = true;
            try (var stream = Files.newInputStream(temporary)) {
                storage.write(finalKey, stream, size, "application/pdf");
            }
            verifyStored(finalKey, hash);
            UUID result =
                    commit.commit(
                            new PaperCommitService.PreparedPaper(
                                    finalizedInput,
                                    runId,
                                    paperId,
                                    sourceId,
                                    staging,
                                    finalKey,
                                    hash,
                                    requestHash,
                                    size),
                            checkpoint);
            if (!paperId.equals(result) && !commit.referencesObject(input.projectId(), finalKey)) {
                storage.delete(finalKey);
            }
            return result;
        } catch (Exception failure) {
            if (finalWritten) storage.delete(finalKey);
            if (failure instanceof IOException io) throw io;
            throw failure;
        } finally {
            storage.delete(staging);
            Files.deleteIfExists(temporary);
        }
    }

    private void requireAccess(PaperInput input) {
        if (!identities.isActive(input.actorUserId()))
            throw new ApiException(
                    HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, "Active account required");
        var project = projects.getProject(input.actorUserId(), input.projectId());
        if (project.status() != ProjectStatus.ACTIVE
                || !project.currentMembership()
                        .effectivePermissions()
                        .contains(ProjectPermissionCode.PAPER_INGEST.code())) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    ErrorCode.PERMISSION_DENIED,
                    "PAPER_INGEST access required on ACTIVE Project");
        }
    }

    private void verifyStored(String key, String expectedHash) throws IOException {
        try (var stream = storage.read(key)) {
            MessageDigest digest = sha256();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = stream.read(buffer)) != -1) digest.update(buffer, 0, count);
            if (!expectedHash.equals(HexFormat.of().formatHex(digest.digest()))) {
                throw new IOException("Paper storage checksum mismatch");
            }
        }
    }

    private static String validateMachineReadable(Path file, PaperIngestionMethod method) {
        try (var document = Loader.loadPDF(file.toFile())) {
            if (document.isEncrypted() || new PDFTextStripper().getText(document).isBlank()) {
                throw new IllegalArgumentException("Paper requires machine-readable text");
            }
            if (method == PaperIngestionMethod.UPLOAD_PDF) {
                String title = document.getDocumentInformation().getTitle();
                if (title == null || title.isBlank()) {
                    throw new IllegalArgumentException("Upload PDF requires Title metadata");
                }
                return title.trim();
            }
            return null;
        } catch (IOException unreadable) {
            throw new IllegalArgumentException("Paper PDF is unreadable", unreadable);
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String requestHash(PaperInput input, String contentHash) {
        MessageDigest digest = sha256();
        String[] fields = {
            input.projectId().toString(),
            input.actorUserId().toString(),
            input.title().trim(),
            normalizeDoi(input.doi()),
            normalizeArxiv(input.arxivId()),
            normalize(input.provider()),
            normalize(input.providerId()),
            input.method(),
            input.sourceReference(),
            input.metadataSource(),
            input.fullTextSource(),
            input.accessLevel(),
            input.rightsBasis(),
            input.attestationReference(),
            input.sourceVersion(),
            input.licenseId(),
            input.licenseUrl(),
            input.providerPolicyVersion(),
            contentHash
        };
        for (String field : fields) {
            byte[] bytes = (field == null ? "" : field).getBytes(StandardCharsets.UTF_8);
            digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
            digest.update(bytes);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    static String normalize(String value) {
        return value == null || value.isBlank() ? null : value.trim().toLowerCase(Locale.ROOT);
    }

    static String normalizeDoi(String value) {
        String normalized = normalize(value);
        return normalized == null
                ? null
                : normalized.replaceFirst("^(https?://(dx\\.)?doi\\.org/|doi:)", "").trim();
    }

    static String normalizeArxiv(String value) {
        String normalized = normalize(value);
        return normalized == null
                ? null
                : normalized.replaceFirst("^(https?://arxiv\\.org/abs/|arxiv:)", "").trim();
    }

    private static PaperIngestionMethod requireInput(PaperInput input) {
        if (input == null
                || input.projectId() == null
                || input.actorUserId() == null
                || input.method() == null
                || input.sourceReference() == null
                || input.sourceReference().isBlank()
                || input.idempotencyKey() == null
                || input.idempotencyKey().isBlank()
                || input.rightsBasis() == null
                || input.rightsBasis().isBlank()
                || input.accessLevel() == null
                || input.metadataSource() == null
                || input.fullTextSource() == null) {
            throw new IllegalArgumentException("Missing Paper identity or provenance");
        }
        PaperIngestionMethod method = PaperIngestionMethod.valueOf(input.method());
        if (method != PaperIngestionMethod.UPLOAD_PDF
                && (input.title() == null || input.title().isBlank())) {
            throw new IllegalArgumentException("Missing Paper title");
        }
        if (method != PaperIngestionMethod.UPLOAD_PDF) {
            new PaperImportReference(method, input.sourceReference());
        }
        return method;
    }
}
