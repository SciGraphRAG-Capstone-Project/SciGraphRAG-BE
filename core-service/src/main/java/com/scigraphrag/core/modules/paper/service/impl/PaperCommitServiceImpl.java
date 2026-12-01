package com.scigraphrag.core.modules.paper.service.impl;

import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.paper.entity.PaperEntity;
import com.scigraphrag.core.modules.paper.repository.PaperJpaRepository;
import com.scigraphrag.core.modules.paper.service.PaperCommitService;
import com.scigraphrag.core.modules.paper.service.PaperIngestionCheckpoint;
import com.scigraphrag.core.modules.paper.service.PaperProcessingCommandService;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PaperCommitServiceImpl implements PaperCommitService {
    private final ProjectService projects;
    private final PaperJpaRepository papers;
    private final AuditService audit;
    private final PaperProcessingCommandService processing;
    private final Clock clock;

    @Override
    @Transactional
    public CommitResult commit(PreparedPaper prepared) {
        return commit(prepared, PaperIngestionCheckpoint.NONE);
    }

    @Override
    @Transactional
    public CommitResult commit(PreparedPaper prepared, PaperIngestionCheckpoint checkpoint) {
        checkpoint.check(PaperIngestionCheckpoint.Stage.BEFORE_FINALIZATION);
        var input = prepared.input();
        UUID memberId =
                projects.requirePaperIngestAccessForUpdate(input.actorUserId(), input.projectId());
        var priorRuns = papers.findPriorRun(input.projectId(), input.idempotencyKey());
        if (!priorRuns.isEmpty()) {
            Object[] prior = priorRuns.getFirst();
            if (prior[0] == null || !prepared.requestHash().equals(prior[1])) {
                throw new IllegalStateException("Idempotency key conflict");
            }
            return new CommitResult((UUID) prior[0], "REPLAYED");
        }
        var candidates =
                papers.findDedupCandidates(
                        input.projectId(),
                        PaperFinalizationServiceImpl.normalizeDoi(input.doi()),
                        PaperFinalizationServiceImpl.normalizeArxiv(input.arxivId()),
                        PaperFinalizationServiceImpl.normalize(input.provider()),
                        PaperFinalizationServiceImpl.normalize(input.providerId()),
                        input.title().trim(),
                        prepared.hash());
        UUID existing = null;
        PaperEntity existingPaper = null;
        for (PaperEntity candidate : candidates) {
            if (!prepared.hash().equals(candidate.getContentSha256())
                    || (existing != null && !existing.equals(candidate.getId()))) {
                throw new IllegalStateException("Strong identifier conflict");
            }
            existing = candidate.getId();
            existingPaper = candidate;
        }
        UUID finalPaperId = existing == null ? prepared.paperId() : existing;
        if (existing == null) {
            papers.saveAndFlush(
                    PaperEntity.create(
                            finalPaperId,
                            input.projectId(),
                            input.title().trim(),
                            prepared.hash(),
                            PaperFinalizationServiceImpl.normalizeDoi(input.doi()),
                            PaperFinalizationServiceImpl.normalizeArxiv(input.arxivId()),
                            PaperFinalizationServiceImpl.normalize(input.provider()),
                            PaperFinalizationServiceImpl.normalize(input.providerId()),
                            metadataSnapshot(input),
                            input.publicationYear(),
                            input.authors(),
                            input.venue(),
                            input.abstractText(),
                            clock.instant()));
        } else {
            existingPaper.enrichMissingMetadata(
                    PaperFinalizationServiceImpl.normalizeDoi(input.doi()),
                    PaperFinalizationServiceImpl.normalizeArxiv(input.arxivId()),
                    PaperFinalizationServiceImpl.normalize(input.provider()),
                    PaperFinalizationServiceImpl.normalize(input.providerId()),
                    input.publicationYear(),
                    input.authors(),
                    input.venue(),
                    input.abstractText(),
                    metadataSnapshot(input));
        }
        papers.insertRun(
                prepared.runId(),
                input.projectId(),
                finalPaperId,
                memberId,
                input.method(),
                input.sourceReference(),
                input.idempotencyKey(),
                prepared.requestHash());
        String sourceObjectKey =
                existing == null
                        ? prepared.finalKey()
                        : papers.findExistingSourceKey(input.projectId(), finalPaperId);
        if (sourceObjectKey == null) {
            throw new IllegalStateException("Existing Paper source missing");
        }
        papers.insertSource(
                prepared.sourceId(),
                input.projectId(),
                finalPaperId,
                prepared.runId(),
                input.method(),
                input.metadataSource(),
                input.fullTextSource(),
                input.sourceReference(),
                prepared.staging(),
                sourceObjectKey,
                prepared.size(),
                prepared.hash(),
                input.accessLevel(),
                input.rightsBasis(),
                input.attestationReference(),
                input.sourceVersion(),
                input.licenseId(),
                input.licenseUrl(),
                input.providerPolicyVersion());
        if (existing == null || !papers.hasLinkedOccurrence(input.projectId(), finalPaperId)) {
            papers.insertLibraryOccurrence(
                    UUID.randomUUID(),
                    input.projectId(),
                    finalPaperId,
                    prepared.sourceId(),
                    memberId);
        }
        if (existing == null) {
            processing.schedule(
                    input.projectId(),
                    finalPaperId,
                    prepared.sourceId(),
                    sourceObjectKey,
                    prepared.hash(),
                    prepared.size(),
                    prepared.runId());
        }
        audit.record(
                input.actorUserId(),
                memberId,
                input.projectId(),
                "PAPER_FINALIZED",
                "PAPER",
                finalPaperId,
                null);
        return new CommitResult(finalPaperId, existing == null ? "CREATED" : "REUSED");
    }

    @Override
    @Transactional(readOnly = true)
    public boolean referencesObject(UUID projectId, String objectKey) {
        return papers.isFinalObjectReferenced(projectId, objectKey);
    }

    private static Map<String, String> metadataSnapshot(
            com.scigraphrag.core.modules.paper.service.PaperFinalizationService.PaperInput input) {
        Map<String, String> snapshot = new LinkedHashMap<>();
        snapshot.put("title", input.title().trim());
        if (input.doi() != null) snapshot.put("doi", input.doi());
        if (input.arxivId() != null) snapshot.put("arxivId", input.arxivId());
        if (input.provider() != null) snapshot.put("provider", input.provider());
        if (input.providerId() != null) snapshot.put("providerId", input.providerId());
        if (input.authors() != null && !input.authors().isEmpty())
            snapshot.put("authors", String.join("; ", input.authors()));
        if (input.venue() != null) snapshot.put("venue", input.venue());
        if (input.abstractText() != null) snapshot.put("abstract", input.abstractText());
        if (input.publicationYear() != null)
            snapshot.put("publicationYear", input.publicationYear().toString());
        snapshot.put("method", input.method());
        snapshot.put("sourceReference", input.sourceReference());
        return snapshot;
    }
}
