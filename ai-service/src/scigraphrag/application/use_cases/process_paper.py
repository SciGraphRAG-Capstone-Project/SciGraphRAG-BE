"""Parse and chunk one immutable paper source, then persist immutable artifacts."""

from pathlib import Path
from tempfile import TemporaryDirectory

from scigraphrag.application.dto.processing_message import ProcessingCommand, ProcessingOutcome
from scigraphrag.application.ports.outbound.artifact_store import ArtifactStore, SourceObjectStore
from scigraphrag.application.ports.outbound.document_parser import DocumentParser
from scigraphrag.application.ports.outbound.model_provider import EmbeddingProvider
from scigraphrag.pipeline.chunking.artifact import (
    ChunkingConfig,
    build_chunk_artifact,
    semantic_chunk_inputs,
)
from scigraphrag.pipeline.source.artifact import ParseLimits, ParseLineage, PdfParseRequest


class ProcessPaper:
    def __init__(
        self,
        parser: DocumentParser,
        sources: SourceObjectStore,
        artifacts: ArtifactStore,
        embeddings: EmbeddingProvider | None = None,
    ) -> None:
        self._parser = parser
        self._sources = sources
        self._artifacts = artifacts
        self._embeddings = embeddings

    def execute(self, command: ProcessingCommand) -> ProcessingOutcome:
        data = command.data
        with TemporaryDirectory(prefix="scigraphrag-") as directory:
            source_path = Path(directory) / "source.pdf"
            self._sources.download_verified(data.sourceObject, source_path)
            parsed = self._parser.parse(
                PdfParseRequest(
                    source_path=source_path,
                    lineage=ParseLineage(
                        project_id=data.projectId,
                        paper_id=data.paperId,
                        source_id=data.sourceId,
                        processing_run_id=data.processingRunId,
                        job_id=data.jobId,
                        configuration_id=data.configurationId,
                        correlation_id=command.correlationId,
                    ),
                    limits=ParseLimits(
                        max_file_size_bytes=data.parseLimits.maxFileSizeBytes,
                        max_pages=data.parseLimits.maxPages,
                        timeout_seconds=data.parseLimits.timeoutSeconds,
                    ),
                )
            )
            vectors: tuple[tuple[float, ...], ...] | None = None
            semantic_model = "lexical-fallback-v1"
            if self._embeddings is not None:
                inputs = semantic_chunk_inputs(parsed, data.chunking.maxCharacters)
                collected: list[tuple[float, ...]] = []
                response_models: set[str] = set()
                for offset in range(0, len(inputs), 128):
                    result = self._embeddings.embed(inputs[offset : offset + 128])
                    collected.extend(result.vectors)
                    response_models.add(result.response_model)
                if inputs and len(response_models) != 1:
                    raise ValueError("semantic chunk embeddings must use one pinned model")
                vectors = tuple(collected)
                if response_models:
                    semantic_model = response_models.pop()
            chunked = build_chunk_artifact(
                parsed,
                configuration=ChunkingConfig(
                    configuration_id=data.configurationId,
                    max_characters=data.chunking.maxCharacters,
                    min_characters=data.chunking.minCharacters,
                    similarity_threshold=data.chunking.similarityThreshold,
                    semantic_model=semantic_model,
                ),
                source_language=data.chunking.sourceLanguage,
                semantic_vectors=vectors,
            )
        prefix = (
            f"projects/{data.projectId}/papers/{data.paperId}/processing/{data.processingRunId}"
        )
        parse_ref = self._artifacts.put_json(f"{prefix}/parse-artifact.json", parsed.to_json())
        chunk_ref = self._artifacts.put_json(f"{prefix}/chunk-artifact.json", chunked.to_json())
        return ProcessingOutcome(
            projectId=data.projectId,
            jobId=data.jobId,
            paperId=data.paperId,
            sourceId=data.sourceId,
            processingRunId=data.processingRunId,
            parseArtifact=parse_ref,
            chunkArtifact=chunk_ref,
            sourceSha256=parsed.source_sha256,
            parseArtifactSha256=parsed.artifact_sha256,
            chunkArtifactSha256=chunked.artifact_sha256,
            conversionStatus=parsed.conversion_status,
            issueCodes=parsed.issues,
        )
