package com.scigraphrag.core.modules.paper.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.dto.request.PaperImportRequest;
import com.scigraphrag.core.modules.paper.enums.PaperIngestionMethod;
import com.scigraphrag.core.modules.paper.repository.PaperJpaRepository;
import com.scigraphrag.core.modules.paper.service.PaperBatchService;
import com.scigraphrag.core.modules.paper.service.PaperImportReference;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PaperBatchServiceImpl implements PaperBatchService {
    private final ProjectService projects;
    private final IdentityDirectoryService identities;
    private final PaperJpaRepository papers;
    private final AuditService audit;

    @Override
    @Transactional
    public BatchView create(
            UUID actor, UUID projectId, String key, List<PaperImportRequest> items) {
        if (items == null || items.isEmpty() || items.size() > 100) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    ErrorCode.VALIDATION_ERROR,
                    "Batch must contain 1 to 100 Paper imports");
        }
        for (var item : items) {
            try {
                if (item == null || item.method() == null) throw new IllegalArgumentException();
                new PaperImportReference(
                        PaperIngestionMethod.valueOf(item.method().name()), item.reference());
            } catch (IllegalArgumentException invalid) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_CONTENT,
                        ErrorCode.VALIDATION_ERROR,
                        "Invalid Paper import reference");
            }
        }
        String hash = hash(items);
        projects.requirePaperIngestAccessForUpdate(actor, projectId);
        var existing = papers.findBatchByKey(projectId, key);
        if (existing != null) {
            if (!existing.getRequestHash().equals(hash))
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        ErrorCode.IDEMPOTENCY_CONFLICT,
                        "Idempotency key conflict");
            return view(projectId, existing.getId());
        }
        UUID id = UUID.randomUUID();
        try {
            papers.insertBatch(id, projectId, actor, key, hash);
            for (int position = 0; position < items.size(); position++) {
                var item = items.get(position);
                papers.insertBatchItem(
                        UUID.randomUUID(),
                        projectId,
                        id,
                        position,
                        item.method().name(),
                        item.reference());
            }
        } catch (org.springframework.dao.DataIntegrityViolationException busy) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.DUPLICATE_RESOURCE,
                    "Project already has a non-terminal Paper ingestion batch");
        }
        return view(projectId, id);
    }

    @Override
    @Transactional(readOnly = true)
    public BatchView get(UUID actor, UUID projectId, UUID batchId) {
        if (!identities.isActive(actor))
            throw new ApiException(
                    HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, "Active account required");
        projects.getProject(actor, projectId);
        var result = view(projectId, batchId);
        if (result == null)
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "Paper ingestion batch not found");
        return result;
    }

    @Override
    @Transactional
    public BatchView cancel(UUID actor, UUID projectId, UUID batchId) {
        if (!identities.isActive(actor))
            throw new ApiException(
                    HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, "Active account required");
        var project = projects.getProject(actor, projectId);
        if (project.status() != ProjectStatus.ACTIVE
                || project.currentMembership() == null
                || !project.currentMembership()
                        .effectivePermissions()
                        .contains(ProjectPermissionCode.PAPER_INGEST_CANCEL.code())) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    ErrorCode.PERMISSION_DENIED,
                    "PAPER_INGEST_CANCEL access required on ACTIVE Project");
        }
        if (papers.findBatch(projectId, batchId) == null)
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "Paper ingestion batch not found");
        papers.lockBatchForFinish(batchId);
        var batch = papers.findBatch(projectId, batchId);
        if (!List.of("QUEUED", "RUNNING", "CANCEL_REQUESTED").contains(batch.getStatus())) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.JOB_NOT_CANCELLABLE,
                    "Paper ingestion batch is already terminal");
        }
        if (!"CANCEL_REQUESTED".equals(batch.getStatus())) {
            papers.requestBatchCancellation(batchId);
            papers.cancelQueuedBatchItems(batchId);
            audit.record(
                    actor,
                    project.currentMembership().id(),
                    projectId,
                    "PAPER_BATCH_CANCEL_REQUESTED",
                    "PAPER_INGESTION_BATCH",
                    batchId,
                    null);
        }
        if (papers.countPendingBatchItems(batchId) == 0) {
            papers.completeBatch(
                    batchId,
                    papers.countCancelledBatchItems(batchId)
                                    == papers.findBatchItems(batchId).size()
                            ? "CANCELLED"
                            : "PARTIALLY_CANCELLED");
        }
        return view(projectId, batchId);
    }

    private BatchView view(UUID projectId, UUID batchId) {
        var batch = papers.findBatch(projectId, batchId);
        if (batch == null) return null;
        var items =
                papers.findBatchItems(batchId).stream()
                        .map(
                                item ->
                                        new ItemView(
                                                item.getId(),
                                                item.getMethod(),
                                                item.getReference(),
                                                item.getStatus(),
                                                item.getPaperId(),
                                                item.getOutcomeCode(),
                                                item.getMessage()))
                        .toList();
        int completed =
                (int)
                        items.stream()
                                .filter(
                                        item ->
                                                List.of("READY", "PARTIAL", "FAILED", "CANCELLED")
                                                        .contains(item.status()))
                                .count();
        return new BatchView(
                batch.getId(),
                batch.getProjectId(),
                batch.getStatus(),
                items.size(),
                completed,
                items,
                batch.getCreatedAt(),
                batch.getCompletedAt());
    }

    private static String hash(List<PaperImportRequest> items) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (var item : items) {
                for (String value : new String[] {item.method().name(), item.reference()}) {
                    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                    digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
                    digest.update(bytes);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
