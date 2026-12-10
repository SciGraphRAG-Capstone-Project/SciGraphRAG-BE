"""Project-scoped graph projection of the validated, unmodified SciGraph artifact.

Online SciGraph uses the original artifact. This projection keeps the product's
existing graph APIs and citations available for the same Project/build.
"""

from __future__ import annotations

from hashlib import sha256
from uuid import NAMESPACE_URL, UUID, uuid5

from scigraph.io.artifact import Artifact
from scigraphrag.application.dto.graph_build_message import BuildPaperInput, GraphBuildManifest
from scigraphrag.pipeline.graph.build import (
    BuildGraphPackage,
    GraphAuxEmbedding,
    GraphClaim,
    GraphEntity,
    GraphEntityMention,
    GraphEvidence,
    GraphSynonymEdge,
    TripleEmbedding,
)
from scigraphrag.pipeline.source.artifact import JsonObject


def _uuid(build_id: UUID, kind: str, research_id: str) -> UUID:
    return uuid5(NAMESPACE_URL, f"{build_id}:scigraph-full:{kind}:{research_id}")


def project_research_artifact(
    manifest: GraphBuildManifest,
    manifest_hash: str,
    artifact: Artifact,
    parse_artifacts: tuple[JsonObject, ...],
) -> BuildGraphPackage:
    """Map K8 records to the product graph without rerunning extraction or embeddings."""
    if len(parse_artifacts) != len(manifest.papers):
        raise ValueError("parse artifact count differs from manifest Papers")
    encoder = artifact.run_config.get("encoder", {})
    research_config = artifact.run_config.get("config", {})
    llm = research_config.get("llm", {}) if isinstance(research_config, dict) else {}
    expected = manifest.scientificConfig
    if (
        not isinstance(encoder, dict)
        or not isinstance(llm, dict)
        or any(
            str(actual) != expected.get(key)
            for key, actual in (
                ("embedding.model", encoder.get("model")),
                ("embedding.revision", encoder.get("revision")),
                ("embedding.dimensions", encoder.get("dimension")),
                ("llm.model", llm.get("model")),
            )
        )
    ):
        raise ValueError("SciGraph model pins differ from the immutable build manifest")
    by_paper: dict[UUID, tuple[BuildPaperInput, JsonObject]] = {
        paper.paperId: (paper, parsed)
        for paper, parsed in zip(manifest.papers, parse_artifacts, strict=True)
    }
    source_paper: dict[str, tuple[BuildPaperInput, JsonObject]] = {}
    for source in artifact.sources:
        paper_id = UUID(source.record_ids[0])
        if paper_id not in by_paper:
            raise ValueError("SciGraph artifact source is outside the immutable Project build")
        source_paper[source.source_id] = by_paper[paper_id]
    sources = {source.source_id: source for source in artifact.sources}
    chunks = sorted(artifact.chunks, key=lambda item: (item.source_id, item.start, item.end))

    def location(source_id: str, start: int) -> tuple[BuildPaperInput, str, int | None]:
        paper, parsed = source_paper[source_id]
        chunk_id = next(
            (
                chunk.chunk_id
                for chunk in chunks
                if chunk.source_id == source_id and chunk.start <= start < chunk.end
            ),
            "",
        )
        if not chunk_id:
            raise ValueError("SciGraph evidence has no source chunk")
        page = None
        elements = parsed.get("elements")
        if isinstance(elements, list):
            for item in elements:
                if not isinstance(item, dict):
                    continue
                raw_start, raw_end = item.get("startOffset"), item.get("endOffset")
                if (
                    isinstance(raw_start, int)
                    and isinstance(raw_end, int)
                    and raw_start <= start < raw_end
                ):
                    pages = item.get("pageNumbers")
                    if isinstance(pages, list) and pages and isinstance(pages[0], int):
                        page = pages[0]
                    break
        return paper, chunk_id, page

    def evidence(record_id: str, source_id: str, start: int, end: int, text: str) -> GraphEvidence:
        paper, chunk_id, page = location(source_id, start)
        if sources[source_id].text[start:end] != text:
            raise ValueError("SciGraph evidence is not an exact source slice")
        return GraphEvidence(
            _uuid(manifest.buildId, "evidence", record_id),
            paper.paperId,
            paper.processing.runId,
            chunk_id,
            text,
            sha256(text.encode()).hexdigest(),
            page,
            None,
            start,
            end,
        )

    evidence_rows = {
        item.evidence_id: evidence(
            item.evidence_id, item.source_id, item.start, item.end, item.text
        )
        for item in artifact.evidence
    }
    entities = tuple(
        GraphEntity(
            _uuid(manifest.buildId, "entity", item.entity_id),
            item.canonical_name,
            "",
            tuple(item.aliases),
        )
        for item in artifact.entities
    )
    mention_entity = {
        mention_id: item.entity_id for item in artifact.entities for mention_id in item.mention_ids
    }
    mentions = tuple(
        GraphEntityMention(
            _uuid(manifest.buildId, "entity", mention_entity[item.mention_id]),
            evidence(
                f"mention:{item.mention_id}",
                item.source_id,
                item.start,
                item.end,
                item.surface_form,
            ),
        )
        for item in artifact.mentions
        if item.mention_id in mention_entity
    )
    claims = tuple(
        GraphClaim(
            _uuid(manifest.buildId, "claim", item.claim_id),
            _uuid(manifest.buildId, "entity", item.subject_entity_id),
            _uuid(manifest.buildId, "entity", item.object_entity_id),
            item.predicate,
            "",
            "",
            {},
            "",
            1.0,
            "ACCEPTED",
            True,
            True,
            evidence_rows[item.evidence_ids[0]].evidence_id,
            tuple(evidence_rows[value].evidence_id for value in item.evidence_ids),
            item.predicate_key,
        )
        for item in artifact.claims
    )
    active = [
        (item, artifact.vectors[row])
        for item, row in zip(artifact.embeddings, artifact.embedding_rows, strict=True)
        if item.status != "STALE" and row is not None
    ]
    triples = tuple(
        TripleEmbedding(
            _uuid(manifest.buildId, "embedding", item.embedding_id),
            _uuid(manifest.buildId, "claim", item.owner_id),
            item.input_hash,
            item.text,
            tuple(float(value) for value in vector),
        )
        for item, vector in active
        if item.kind == "triple_context"
    )
    kind_map = {
        "entity_name": "ENTITY_NAME",
        "entity_profile": "ENTITY_PROFILE",
        "chunk_text": "CHUNK_TEXT",
    }
    auxiliary = tuple(
        GraphAuxEmbedding(
            _uuid(manifest.buildId, "embedding", item.embedding_id),
            str(_uuid(manifest.buildId, "entity", item.owner_id))
            if item.kind != "chunk_text"
            else item.owner_id,
            kind_map[item.kind],
            item.representation_version,
            item.input_hash,
            item.text,
            tuple(float(value) for value in vector),
        )
        for item, vector in active
        if item.kind in kind_map
    )
    synonyms = tuple(
        GraphSynonymEdge(
            _uuid(manifest.buildId, "synonym", item.synonym_id),
            _uuid(manifest.buildId, "entity", item.entity_id_a),
            _uuid(manifest.buildId, "entity", item.entity_id_b),
            item.weight,
        )
        for item in artifact.synonym_edges
    )
    return BuildGraphPackage(
        manifest.projectId,
        manifest.buildId,
        manifest_hash,
        manifest.pipelineConfigId,
        entities,
        tuple(evidence_rows.values()),
        claims,
        triples,
        dict(manifest.scientificConfig),
        mentions,
        auxiliary_embeddings=auxiliary,
        synonym_edges=synonyms,
    )
