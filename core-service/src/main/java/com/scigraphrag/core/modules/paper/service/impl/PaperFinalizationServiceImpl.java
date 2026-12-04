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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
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
        return finalizePaperWithOutcome(input, content, PaperIngestionCheckpoint.NONE).paperId();
    }

    @Override
    public UUID finalizePaper(
            PaperInput input, InputStream content, PaperIngestionCheckpoint checkpoint)
            throws IOException {
        return finalizePaperWithOutcome(input, content, checkpoint).paperId();
    }

    @Override
    public FinalizationResult finalizePaperWithOutcome(PaperInput input, InputStream content)
            throws IOException {
        return finalizePaperWithOutcome(input, content, PaperIngestionCheckpoint.NONE);
    }

    @Override
    public FinalizationResult finalizePaperWithOutcome(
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
            UploadMetadata metadata = validateMachineReadable(temporary, method);
            PaperInput finalizedInput =
                    method == PaperIngestionMethod.UPLOAD_PDF
                            ? input.withUploadMetadata(
                                    metadata.title() == null ? input.title() : metadata.title(),
                                    metadata.doi(),
                                    metadata.arxivId(),
                                    metadata.publicationYear(),
                                    metadata.authors(),
                                    metadata.venue(),
                                    metadata.abstractText())
                            : input;
            if (finalizedInput.title() == null || finalizedInput.title().isBlank()) {
                throw new IllegalArgumentException("Title metadata is required");
            }
            String requestHash = requestHash(finalizedInput, hash);
            checkpoint.check(PaperIngestionCheckpoint.Stage.BEFORE_FINALIZATION);
            finalWritten = true;
            try (var stream = Files.newInputStream(temporary)) {
                storage.write(finalKey, stream, size, "application/pdf");
            }
            verifyStored(finalKey, hash);
            var result =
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
            if (!paperId.equals(result.paperId())
                    && !commit.referencesObject(input.projectId(), finalKey)) {
                storage.delete(finalKey);
            }
            return new FinalizationResult(result.paperId(), result.outcome());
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

    private static UploadMetadata validateMachineReadable(Path file, PaperIngestionMethod method) {
        try (var document = Loader.loadPDF(file.toFile())) {
            String extractedText =
                    document.isEncrypted() ? null : new PDFTextStripper().getText(document);
            if (extractedText == null || extractedText.isBlank()) {
                throw new IllegalArgumentException("Paper requires machine-readable text");
            }
            if (method == PaperIngestionMethod.UPLOAD_PDF) {
                PDDocumentInformation info = document.getDocumentInformation();
                String title = clean(info.getTitle(), 2000);
                return new UploadMetadata(
                        title == null ? titleFromFirstPageLayout(document) : title,
                        embeddedDoi(info),
                        embeddedArxivId(info),
                        publicationYear(info),
                        authors(info.getAuthor()),
                        custom(info, 2000, "Venue", "venue", "Journal", "journal"),
                        custom(info, 20000, "Abstract", "abstract"));
            }
            return UploadMetadata.EMPTY;
        } catch (IOException unreadable) {
            throw new IllegalArgumentException("Paper PDF is unreadable", unreadable);
        }
    }

    private static String titleFromFirstPageLayout(PDDocument document) throws IOException {
        if (document.getNumberOfPages() == 0) return null;
        var page = document.getPage(0);
        var stripper = new FirstPageLayoutStripper();
        stripper.getText(document);
        return stripper.title(page.getCropBox().getHeight());
    }

    private static final class FirstPageLayoutStripper extends PDFTextStripper {
        private final List<LayoutLine> lines = new ArrayList<>();

        private FirstPageLayoutStripper() throws IOException {
            setStartPage(1);
            setEndPage(1);
            setSortByPosition(true);
        }

        @Override
        protected void writeString(String text, List<TextPosition> positions) {
            String value = clean(text == null ? null : text.replaceAll("\\s+", " "), 2000);
            if (value == null || positions.isEmpty()) return;
            double fontSize =
                    positions.stream().mapToDouble(TextPosition::getFontSizeInPt).max().orElse(0);
            double y = positions.stream().mapToDouble(TextPosition::getYDirAdj).average().orElse(0);
            double x = positions.stream().mapToDouble(TextPosition::getXDirAdj).min().orElse(0);
            lines.add(new LayoutLine(value, fontSize, x, y));
        }

        private String title(double pageHeight) {
            List<LayoutLine> meaningful =
                    mergeVisualLines(lines).stream()
                            .filter(line -> line.text().length() >= 8)
                            .filter(
                                    line ->
                                            line.text().chars().filter(Character::isLetter).count()
                                                    >= 5)
                            .toList();
            if (meaningful.isEmpty()) return null;

            double bodyFont = medianFontSize(meaningful);
            List<LayoutLine> upperPage =
                    meaningful.stream()
                            .filter(line -> line.y() >= pageHeight * 0.04)
                            .filter(line -> line.y() <= pageHeight * 0.42)
                            .toList();
            double largestUpperFont =
                    upperPage.stream().mapToDouble(LayoutLine::fontSize).max().orElse(0);
            if (largestUpperFont < bodyFont * 1.18) return null;

            double titleFontFloor = Math.max(bodyFont * 1.18, largestUpperFont * 0.70);
            List<LayoutLine> titleLines =
                    upperPage.stream()
                            .filter(line -> line.fontSize() >= titleFontFloor)
                            .sorted(Comparator.comparingDouble(LayoutLine::y))
                            .toList();
            if (titleLines.isEmpty()) return null;
            double firstY = titleLines.getFirst().y();
            double maxGap = Math.max(30, largestUpperFont * 2.2);
            List<String> contiguous = new ArrayList<>();
            double previousY = firstY;
            for (LayoutLine line : titleLines) {
                if (!contiguous.isEmpty() && line.y() - previousY > maxGap) break;
                contiguous.add(line.text());
                previousY = line.y();
            }
            return clean(String.join(" ", contiguous).replaceAll("\\s+", " "), 2000);
        }

        private static List<LayoutLine> mergeVisualLines(List<LayoutLine> fragments) {
            List<LayoutLine> sorted =
                    fragments.stream()
                            .sorted(
                                    Comparator.comparingDouble(LayoutLine::y)
                                            .thenComparingDouble(LayoutLine::x))
                            .toList();
            List<LayoutLine> merged = new ArrayList<>();
            for (LayoutLine fragment : sorted) {
                if (merged.isEmpty() || Math.abs(fragment.y() - merged.getLast().y()) > 1.5) {
                    merged.add(fragment);
                    continue;
                }
                LayoutLine previous = merged.removeLast();
                merged.add(
                        new LayoutLine(
                                previous.text() + " " + fragment.text(),
                                Math.max(previous.fontSize(), fragment.fontSize()),
                                Math.min(previous.x(), fragment.x()),
                                previous.y()));
            }
            return merged;
        }

        private static double medianFontSize(List<LayoutLine> candidates) {
            double[] fonts =
                    candidates.stream()
                            .mapToDouble(LayoutLine::fontSize)
                            .filter(size -> size > 0)
                            .sorted()
                            .toArray();
            if (fonts.length == 0) return 0;
            int middle = fonts.length / 2;
            return fonts.length % 2 == 0 ? (fonts[middle - 1] + fonts[middle]) / 2 : fonts[middle];
        }
    }

    private record LayoutLine(String text, double fontSize, double x, double y) {}

    private static List<String> authors(String raw) {
        String value = clean(raw, 10000);
        if (value == null) return null;
        List<String> result =
                Arrays.stream(value.split("[;\\r\\n]+"))
                        .map(author -> clean(author, 500))
                        .filter(java.util.Objects::nonNull)
                        .distinct()
                        .limit(100)
                        .toList();
        return result.isEmpty() ? null : result;
    }

    private static Integer publicationYear(PDDocumentInformation info) {
        String value = custom(info, 4, "PublicationYear", "publicationYear", "Year", "year");
        if (value == null || !value.matches("\\d{4}")) return null;
        int year = Integer.parseInt(value);
        return year >= 1000 && year <= 3000 ? year : null;
    }

    private static String embeddedDoi(PDDocumentInformation info) {
        String value = normalizeDoi(custom(info, 500, "DOI", "doi"));
        return value != null && value.matches("10\\.\\d{4,9}/\\S+") ? value : null;
    }

    private static String embeddedArxivId(PDDocumentInformation info) {
        String value = normalizeArxiv(custom(info, 200, "arXiv", "arxiv", "ArXiv"));
        return value != null && value.matches("(?:\\d{4}\\.\\d{4,5}|[a-z-]+/\\d{7})(?:v\\d+)?")
                ? value
                : null;
    }

    private static String custom(PDDocumentInformation info, int maxLength, String... keys) {
        for (String key : keys) {
            String value = clean(info.getCustomMetadataValue(key), maxLength);
            if (value != null) return value;
        }
        return null;
    }

    private static String clean(String value, int maxLength) {
        if (value == null) return null;
        String cleaned = value.trim();
        return cleaned.isEmpty() || cleaned.length() > maxLength ? null : cleaned;
    }

    private record UploadMetadata(
            String title,
            String doi,
            String arxivId,
            Integer publicationYear,
            List<String> authors,
            String venue,
            String abstractText) {
        private static final UploadMetadata EMPTY =
                new UploadMetadata(null, null, null, null, null, null, null);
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
