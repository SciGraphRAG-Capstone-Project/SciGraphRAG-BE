"""Versioned graph extraction and embedding assembly."""

import json
import re
import unicodedata
from dataclasses import dataclass, replace
from hashlib import sha256
from typing import Any, cast
from uuid import NAMESPACE_URL, UUID, uuid5

from scigraphrag.application.dto.graph_build_message import (
    BuildPaperInput,
    GraphBuildManifest,
    OntologyTerm,
)
from scigraphrag.application.ports.outbound.artifact_store import (
    ArtifactIntegrityError,
    CheckpointStore,
)
from scigraphrag.application.ports.outbound.model_provider import (
    ChatMessage,
    EmbeddingProvider,
    LlmProvider,
    StructuredGenerationRequest,
)
from scigraphrag.pipeline.source.artifact import JsonObject


@dataclass(frozen=True, slots=True)
class GraphEntity:
    entity_id: UUID
    canonical_name: str
    entity_type: str
    aliases: tuple[str, ...]


@dataclass(frozen=True, slots=True)
class GraphEvidence:
    evidence_id: UUID
    paper_id: UUID
    processing_version_id: UUID
    chunk_id: str
    text: str
    checksum: str
    page: int | None
    section: str | None
    start_offset: int
    end_offset: int


@dataclass(frozen=True, slots=True)
class GraphEntityMention:
    entity_id: UUID
    evidence: GraphEvidence


@dataclass(frozen=True, slots=True)
class GraphClaim:
    claim_id: UUID
    subject_entity_id: UUID
    object_entity_id: UUID
    predicate: str
    polarity: str
    modality: str
    qualifiers: JsonObject
    context: str
    quality: float
    status: str
    valid: bool
    active: bool
    evidence_id: UUID
    evidence_ids: tuple[UUID, ...] = ()
    predicate_key: str = ""


@dataclass(frozen=True, slots=True)
class TripleEmbedding:
    embedding_id: UUID
    claim_id: UUID
    input_hash: str
    text: str
    vector: tuple[float, ...]


@dataclass(frozen=True, slots=True)
class GraphAuxEmbedding:
    embedding_id: UUID
    owner_id: str
    kind: str
    representation_version: str
    input_hash: str
    text: str
    vector: tuple[float, ...]


@dataclass(frozen=True, slots=True)
class GraphSynonymEdge:
    synonym_id: UUID
    entity_id_a: UUID
    entity_id_b: UUID
    weight: float


class ClaimStageValidationError(ValueError):
    """A single model-produced Claim failed deterministic stage validation."""


class EntityMentionValidationError(ValueError):
    """A model-produced Entity could not be grounded in its source chunk."""


EXTRACTION_CHECKPOINT_SCHEMA_VERSION = 2
EXTRACTION_PROMPT = (
    "Extract only explicit scientific entities and source-grounded binary claims. "
    "Every entity mentionQuote and claim evidenceQuote must be an exact substring. "
    "Represent qualifiers as name/value entries. Do not infer transitive relations. "
    "Claim endpoints must be distinct entities; never emit a self-relation. Use "
    "NEEDS_REVIEW when polarity, attribution, or endpoints are ambiguous. Judge every "
    "claim with G/A/E/C values in [0,1]. "
    "Use the supplied research domain to interpret terms. Prefer an ontology code whenever "
    "the meaning matches either that code, its canonical name, or its description. Ontology "
    "is preferred vocabulary, not a closed list: retain a concise new type or predicate when "
    "no supplied ontology term has the same meaning. Never force an incorrect ontology match."
)


@dataclass(frozen=True, slots=True)
class BuildGraphPackage:
    project_id: UUID
    build_id: UUID
    manifest_hash: str
    pipeline_config_id: str
    entities: tuple[GraphEntity, ...]
    evidence: tuple[GraphEvidence, ...]
    claims: tuple[GraphClaim, ...]
    embeddings: tuple[TripleEmbedding, ...]
    model_pins: dict[str, str]
    entity_mentions: tuple[GraphEntityMention, ...] = ()
    rejected_claim_count: int = 0
    rejected_entity_mention_count: int = 0
    auxiliary_embeddings: tuple[GraphAuxEmbedding, ...] = ()
    synonym_edges: tuple[GraphSynonymEdge, ...] = ()


class GraphExtractor:
    def __init__(
        self,
        llm: LlmProvider,
        embeddings: EmbeddingProvider,
        *,
        llm_max_output_tokens: int,
        checkpoint_store: CheckpointStore | None = None,
    ) -> None:
        self._llm = llm
        self._embeddings = embeddings
        self._llm_max_output_tokens = llm_max_output_tokens
        self._checkpoints = checkpoint_store

    def build(
        self,
        manifest: GraphBuildManifest,
        manifest_hash: str,
        chunk_artifacts: tuple[JsonObject, ...],
    ) -> BuildGraphPackage:
        if manifest.pipelineConfigId.startswith("scigraph-v2-"):
            from scigraphrag.pipeline.graph.scigraph_v2 import build_scigraph_v2

            return build_scigraph_v2(self, manifest, manifest_hash, chunk_artifacts)
        if len(chunk_artifacts) != len(manifest.papers):
            raise ValueError("one verified chunk artifact is required per manifest Paper")
        entities: dict[tuple[str, str], GraphEntity] = {}
        evidence_by_id: dict[UUID, GraphEvidence] = {}
        claims: list[GraphClaim] = []
        entity_mentions: dict[UUID, GraphEntityMention] = {}
        rejected_claim_count = 0
        rejected_entity_mention_count = 0
        triple_texts: list[str] = []
        triple_claims: list[UUID] = []
        entity_type_lookup = _ontology_lookup(
            manifest.ontology.entityTypes if manifest.ontology else ()
        )
        relation_type_lookup = _ontology_lookup(
            manifest.ontology.relationTypes if manifest.ontology else ()
        )
        for paper, artifact in zip(manifest.papers, chunk_artifacts, strict=True):
            self._validate_artifact(manifest, paper, artifact)
            for chunk in _chunks(artifact):
                extracted, pending_checkpoint = self._extract_chunk(
                    manifest, paper, manifest_hash, chunk
                )
                local_entities: dict[str, GraphEntity] = {}
                for item in _object_list(extracted, "entities"):
                    local_id = _required_text(item, "localId")
                    name = _required_text(item, "name")
                    extracted_type = _required_text(item, "type")
                    entity_type = entity_type_lookup.get(
                        _normalize(extracted_type), extracted_type.strip()
                    )
                    key = (_normalize(name), _normalize(entity_type))
                    existing_entity = entities.get(key)
                    aliases = tuple(sorted(set(_string_list(item.get("aliases", [])))))
                    if existing_entity is None:
                        entity = GraphEntity(
                            entity_id=uuid5(
                                NAMESPACE_URL,
                                f"{manifest.projectId}:{manifest.buildId}:entity:{key[0]}:{key[1]}",
                            ),
                            canonical_name=name.strip(),
                            entity_type=entity_type.strip(),
                            aliases=aliases,
                        )
                    elif aliases:
                        merged_aliases = tuple(sorted(set((*existing_entity.aliases, *aliases))))
                        entity = replace(existing_entity, aliases=merged_aliases)
                    else:
                        entity = existing_entity
                    try:
                        mention = self._entity_mention(manifest, paper, chunk, item, entity)
                    except EntityMentionValidationError:
                        rejected_entity_mention_count += 1
                        continue
                    entities[key] = entity
                    local_entities[local_id] = entity
                    entity_mentions.setdefault(mention.evidence.evidence_id, mention)
                for item in _object_list(extracted, "claims"):
                    try:
                        claim, evidence, triple = self._claim(
                            manifest,
                            paper,
                            chunk,
                            item,
                            local_entities,
                            relation_type_lookup,
                        )
                    except ClaimStageValidationError:
                        rejected_claim_count += 1
                        continue
                    if evidence.evidence_id in evidence_by_id:
                        raise ValueError("duplicate deterministic Evidence identity")
                    evidence_by_id[evidence.evidence_id] = evidence
                    claims.append(claim)
                    if claim.status == "ACCEPTED" and claim.valid and claim.active:
                        triple_claims.append(claim.claim_id)
                        triple_texts.append(triple)
                if pending_checkpoint is not None and self._checkpoints is not None:
                    checkpoint_object_key, checkpoint_value = pending_checkpoint
                    self._checkpoints.put_json(checkpoint_object_key, checkpoint_value)
        vector_result = self._embeddings.embed(tuple(triple_texts)) if triple_texts else None
        embeddings = tuple(
            TripleEmbedding(
                embedding_id=uuid5(NAMESPACE_URL, f"triple-context:{claim_id}"),
                claim_id=claim_id,
                input_hash=sha256(text.encode()).hexdigest(),
                text=text,
                vector=vector,
            )
            for claim_id, text, vector in zip(
                triple_claims,
                triple_texts,
                vector_result.vectors if vector_result else (),
                strict=True,
            )
        )
        if len(embeddings) != len(triple_claims):
            raise ValueError("eligible Claim vector completeness gate failed")
        return BuildGraphPackage(
            project_id=manifest.projectId,
            build_id=manifest.buildId,
            manifest_hash=manifest_hash,
            pipeline_config_id=manifest.pipelineConfigId,
            entities=tuple(sorted(entities.values(), key=lambda item: str(item.entity_id))),
            evidence=tuple(sorted(evidence_by_id.values(), key=lambda item: str(item.evidence_id))),
            claims=tuple(sorted(claims, key=lambda item: str(item.claim_id))),
            embeddings=embeddings,
            model_pins=dict(manifest.scientificConfig),
            entity_mentions=tuple(
                sorted(entity_mentions.values(), key=lambda item: str(item.evidence.evidence_id))
            ),
            rejected_claim_count=rejected_claim_count,
            rejected_entity_mention_count=rejected_entity_mention_count,
        )

    @staticmethod
    def _entity_mention(
        manifest: GraphBuildManifest,
        paper: BuildPaperInput,
        chunk: JsonObject,
        item: JsonObject,
        entity: GraphEntity,
    ) -> GraphEntityMention:
        model_quote = _required_text(item, "mentionQuote")
        chunk_text = _required_text(chunk, "text")
        grounded = _grounded_substring(
            chunk_text,
            model_quote,
            fallbacks=(entity.canonical_name, *entity.aliases),
        )
        if grounded is None:
            raise EntityMentionValidationError(
                "Entity mention could not be grounded in the source chunk"
            )
        quote, relative = grounded
        chunk_id = _required_text(chunk, "chunkId")
        evidence_id = uuid5(
            NAMESPACE_URL,
            f"{manifest.buildId}:{paper.paperId}:{chunk_id}:entity-mention:"
            f"{entity.entity_id}:{relative}:{quote}",
        )
        start = _required_int(chunk, "startOffset") + relative
        pages = chunk.get("pageNumbers", [])
        page = pages[0] if isinstance(pages, list) and pages and isinstance(pages[0], int) else None
        sections = chunk.get("sectionPath", [])
        section = (
            sections[-1]
            if isinstance(sections, list) and sections and isinstance(sections[-1], str)
            else None
        )
        return GraphEntityMention(
            entity_id=entity.entity_id,
            evidence=GraphEvidence(
                evidence_id=evidence_id,
                paper_id=paper.paperId,
                processing_version_id=paper.processing.runId,
                chunk_id=chunk_id,
                text=quote,
                checksum=sha256(quote.encode()).hexdigest(),
                page=page,
                section=section,
                start_offset=start,
                end_offset=start + len(quote),
            ),
        )

    def _extract_chunk(
        self,
        manifest: GraphBuildManifest,
        paper: BuildPaperInput,
        manifest_hash: str,
        chunk: JsonObject,
    ) -> tuple[JsonObject, tuple[str, JsonObject] | None]:
        text = _required_text(chunk, "text")
        checkpoint_key = _checkpoint_key(manifest, paper, chunk)
        expected = _checkpoint_identity(manifest, paper, manifest_hash, chunk)
        if self._checkpoints is not None:
            loaded_checkpoint = self._checkpoints.get_json_if_exists_verified(checkpoint_key)
            if loaded_checkpoint is not None:
                return _checkpoint_result(loaded_checkpoint, expected), None
        generation = self._llm.generate_structured(
            StructuredGenerationRequest(
                messages=(
                    ChatMessage(
                        role="system",
                        content=_extraction_prompt(manifest),
                    ),
                    ChatMessage(role="user", content=text),
                ),
                json_schema=_extraction_schema(),
                max_output_tokens=self._llm_max_output_tokens,
            )
        )
        result_hash = _canonical_hash(generation.value)
        new_checkpoint: JsonObject = {
            **expected,
            "responseModel": generation.response_model,
            "resultSha256": result_hash,
            "result": generation.value,
        }
        return generation.value, (checkpoint_key, new_checkpoint)

    def _claim(
        self,
        manifest: GraphBuildManifest,
        paper: BuildPaperInput,
        chunk: JsonObject,
        item: JsonObject,
        local_entities: dict[str, GraphEntity],
        relation_type_lookup: dict[str, str],
    ) -> tuple[GraphClaim, GraphEvidence, str]:
        local_id = _claim_text(item, "localId")
        subject = local_entities.get(_claim_text(item, "subjectLocalId"))
        object_ = local_entities.get(_claim_text(item, "objectLocalId"))
        if subject is None or object_ is None or subject.entity_id == object_.entity_id:
            raise ClaimStageValidationError(
                "Claim endpoints must resolve to distinct extracted entities"
            )
        extracted_predicate = _claim_text(item, "predicate")
        predicate = relation_type_lookup.get(
            _normalize(extracted_predicate), extracted_predicate.strip()
        )
        model_quote = _claim_text(item, "evidenceQuote")
        chunk_text = _required_text(chunk, "text")
        grounded = _grounded_substring(chunk_text, model_quote)
        if grounded is None:
            raise ClaimStageValidationError("Claim evidence quote is not an exact chunk substring")
        quote, relative = grounded
        scores = item.get("judge")
        if not isinstance(scores, dict):
            raise ClaimStageValidationError("Claim judge output is required")
        values = tuple(
            _claim_score(scores, field)
            for field in ("grammar", "attribution", "evidence", "context")
        )
        quality = 0.15 * values[0] + 0.25 * values[1] + 0.35 * values[2] + 0.25 * values[3]
        status = item.get("status")
        if status not in {"ACCEPTED", "NEEDS_REVIEW"}:
            raise ClaimStageValidationError("Claim status must be ACCEPTED or NEEDS_REVIEW")
        chunk_id = _required_text(chunk, "chunkId")
        claim_id = uuid5(
            NAMESPACE_URL,
            f"{manifest.buildId}:{paper.paperId}:{chunk_id}:claim:{local_id}:"
            f"{subject.entity_id}:{object_.entity_id}",
        )
        evidence_id = uuid5(NAMESPACE_URL, f"{claim_id}:evidence:{relative}:{quote}")
        start = _required_int(chunk, "startOffset") + relative
        pages = chunk.get("pageNumbers", [])
        page = pages[0] if isinstance(pages, list) and pages and isinstance(pages[0], int) else None
        sections = chunk.get("sectionPath", [])
        section = (
            sections[-1]
            if isinstance(sections, list) and sections and isinstance(sections[-1], str)
            else None
        )
        evidence = GraphEvidence(
            evidence_id=evidence_id,
            paper_id=paper.paperId,
            processing_version_id=paper.processing.runId,
            chunk_id=chunk_id,
            text=quote,
            checksum=sha256(quote.encode()).hexdigest(),
            page=page,
            section=section,
            start_offset=start,
            end_offset=start + len(quote),
        )
        qualifiers = _qualifiers(item.get("qualifiers", []))
        claim = GraphClaim(
            claim_id=claim_id,
            subject_entity_id=subject.entity_id,
            object_entity_id=object_.entity_id,
            predicate=predicate,
            polarity=_claim_text(item, "polarity"),
            modality=_claim_text(item, "modality"),
            qualifiers=qualifiers,
            context=str(item.get("context", "")).strip(),
            quality=quality,
            status=str(status),
            valid=True,
            active=status == "ACCEPTED",
            evidence_id=evidence_id,
        )
        triple = json.dumps(
            {
                "subject": {"name": subject.canonical_name, "type": subject.entity_type},
                "predicate": predicate,
                "object": {"name": object_.canonical_name, "type": object_.entity_type},
                "polarity": claim.polarity,
                "modality": claim.modality,
                "qualifiers": qualifiers,
                "context": claim.context,
                "evidence": quote,
            },
            ensure_ascii=False,
            separators=(",", ":"),
            sort_keys=True,
        )
        return claim, evidence, triple

    @staticmethod
    def _validate_artifact(
        manifest: GraphBuildManifest, paper: BuildPaperInput, artifact: JsonObject
    ) -> None:
        self_hash = artifact.get("artifactSha256")
        if not isinstance(self_hash, str):
            raise ValueError("chunk artifact self-hash is missing")
        semantic_payload = {
            field: value for field, value in artifact.items() if field != "artifactSha256"
        }
        semantic_hash = sha256(
            json.dumps(
                semantic_payload,
                ensure_ascii=False,
                separators=(",", ":"),
                sort_keys=True,
            ).encode("utf-8")
        ).hexdigest()
        if self_hash != semantic_hash:
            raise ValueError("chunk artifact self-hash is invalid")
        lineage = artifact.get("lineage")
        if not isinstance(lineage, dict):
            raise ValueError("chunk artifact lineage is missing")
        expected = {
            "projectId": str(manifest.projectId),
            "paperId": str(paper.paperId),
            "sourceId": str(paper.sourceId),
            "processingRunId": str(paper.processing.runId),
        }
        if any(str(lineage.get(field)) != value for field, value in expected.items()):
            raise ValueError("chunk artifact lineage differs from build manifest")


def _chunks(artifact: JsonObject) -> tuple[JsonObject, ...]:
    chunks = artifact.get("chunks")
    if not isinstance(chunks, list):
        raise ValueError("chunk artifact chunks must be an array")
    return tuple(item for item in chunks if isinstance(item, dict))


def _checkpoint_key(manifest: GraphBuildManifest, paper: BuildPaperInput, chunk: JsonObject) -> str:
    chunk_id = _required_text(chunk, "chunkId")
    safe_chunk_id = sha256(chunk_id.encode("utf-8")).hexdigest()
    return (
        f"projects/{manifest.projectId}/graph-builds/{manifest.buildId}/extractions/"
        f"{paper.paperId}/{safe_chunk_id}.json"
    )


def _checkpoint_identity(
    manifest: GraphBuildManifest,
    paper: BuildPaperInput,
    manifest_hash: str,
    chunk: JsonObject,
) -> JsonObject:
    contract = {
        "prompt": _extraction_prompt(manifest),
        "schema": _extraction_schema(),
    }
    return {
        "schemaVersion": EXTRACTION_CHECKPOINT_SCHEMA_VERSION,
        "projectId": str(manifest.projectId),
        "buildId": str(manifest.buildId),
        "paperId": str(paper.paperId),
        "chunkId": _required_text(chunk, "chunkId"),
        "chunkSha256": _canonical_hash(chunk),
        "manifestSha256": manifest_hash,
        "pipelineConfigId": manifest.pipelineConfigId,
        "scientificConfig": dict(manifest.scientificConfig),
        "extractionContractSha256": _canonical_hash(contract),
    }


def _checkpoint_result(checkpoint: JsonObject, expected: JsonObject) -> JsonObject:
    for field, expected_value in expected.items():
        if checkpoint.get(field) != expected_value:
            raise ArtifactIntegrityError(f"graph extraction checkpoint identity differs at {field}")
    result = checkpoint.get("result")
    result_hash = checkpoint.get("resultSha256")
    if not isinstance(result, dict) or any(not isinstance(key, str) for key in result):
        raise ArtifactIntegrityError("graph extraction checkpoint result must be an object")
    if not isinstance(result_hash, str) or _canonical_hash(result) != result_hash:
        raise ArtifactIntegrityError("graph extraction checkpoint result checksum is invalid")
    return result


def _canonical_hash(value: object) -> str:
    return sha256(
        json.dumps(
            value,
            ensure_ascii=False,
            separators=(",", ":"),
            sort_keys=True,
        ).encode("utf-8")
    ).hexdigest()


def _object_list(value: JsonObject, field: str) -> tuple[JsonObject, ...]:
    items = value.get(field)
    if not isinstance(items, list) or any(not isinstance(item, dict) for item in items):
        raise ValueError(f"model output {field} must be an object array")
    return tuple(cast(JsonObject, item) for item in items)


def _required_text(value: JsonObject, field: str) -> str:
    item = value.get(field)
    if not isinstance(item, str) or not item.strip():
        raise ValueError(f"{field} must be non-blank text")
    return item


def _required_int(value: JsonObject, field: str) -> int:
    item = value.get(field)
    if isinstance(item, bool) or not isinstance(item, int) or item < 0:
        raise ValueError(f"{field} must be a non-negative integer")
    return item


def _string_list(value: Any) -> tuple[str, ...]:
    if not isinstance(value, list) or any(not isinstance(item, str) for item in value):
        raise ValueError("aliases must be a string array")
    return tuple(item.strip() for item in value if item.strip())


def _qualifiers(value: Any) -> JsonObject:
    if not isinstance(value, list):
        raise ClaimStageValidationError("Claim qualifiers must be a name/value array")
    result: JsonObject = {}
    for item in value:
        if not isinstance(item, dict):
            raise ClaimStageValidationError("Claim qualifier must be an object")
        name = item.get("name")
        qualifier_value = item.get("value")
        if not isinstance(name, str) or not name.strip():
            raise ClaimStageValidationError("Claim qualifier name must be non-blank")
        if not isinstance(qualifier_value, str) or not qualifier_value.strip():
            raise ClaimStageValidationError("Claim qualifier value must be non-blank")
        normalized_name = name.strip()
        if normalized_name in result:
            raise ClaimStageValidationError("Claim qualifier names must be unique")
        result[normalized_name] = qualifier_value.strip()
    return result


def _score(value: dict[str, Any], field: str) -> float:
    item = value.get(field)
    if isinstance(item, bool) or not isinstance(item, int | float) or not 0 <= item <= 1:
        raise ValueError(f"judge {field} must be within [0,1]")
    return float(item)


def _claim_text(value: JsonObject, field: str) -> str:
    try:
        return _required_text(value, field)
    except ValueError as error:
        raise ClaimStageValidationError(str(error)) from error


def _claim_score(value: dict[str, Any], field: str) -> float:
    try:
        return _score(value, field)
    except ValueError as error:
        raise ClaimStageValidationError(str(error)) from error


def _normalize(value: str) -> str:
    return " ".join(unicodedata.normalize("NFKC", value).casefold().split())


def _grounded_substring(
    chunk_text: str,
    model_quote: str,
    *,
    fallbacks: tuple[str, ...] = (),
) -> tuple[str, int] | None:
    """Return source-exact text and offset for a conservatively aligned model quote."""
    candidates = tuple(dict.fromkeys((model_quote.strip(), *(item.strip() for item in fallbacks))))
    chunk_tokens = _token_spans(chunk_text)
    normalized_chunk_tokens = tuple(_normalize(token) for token, _, _ in chunk_tokens)
    for candidate in candidates:
        if not candidate:
            continue
        exact = chunk_text.find(candidate)
        if exact >= 0:
            return candidate, exact
        case_insensitive = re.search(re.escape(candidate), chunk_text, flags=re.IGNORECASE)
        if case_insensitive is not None:
            start, end = case_insensitive.span()
            return chunk_text[start:end], start
        candidate_tokens = tuple(
            _normalize(match.group(0)) for match in re.finditer(r"\w+", candidate)
        )
        if not candidate_tokens or len(candidate_tokens) > len(normalized_chunk_tokens):
            continue
        width = len(candidate_tokens)
        for index in range(len(normalized_chunk_tokens) - width + 1):
            if normalized_chunk_tokens[index : index + width] != candidate_tokens:
                continue
            start = chunk_tokens[index][1]
            end = chunk_tokens[index + width - 1][2]
            return chunk_text[start:end], start
    return None


def _token_spans(value: str) -> tuple[tuple[str, int, int], ...]:
    return tuple(
        (match.group(0), match.start(), match.end()) for match in re.finditer(r"\w+", value)
    )


def _ontology_lookup(terms: tuple[OntologyTerm, ...]) -> dict[str, str]:
    lookup: dict[str, str] = {}
    for term in terms:
        canonical = term.code.strip()
        lookup[_normalize(term.code)] = canonical
        lookup[_normalize(term.name)] = canonical
    return lookup


def _extraction_prompt(manifest: GraphBuildManifest) -> str:
    if manifest.ontology is None:
        return EXTRACTION_PROMPT
    context = {
        "releaseVersion": manifest.ontology.releaseVersion,
        "domainPath": [term.model_dump(mode="json") for term in manifest.ontology.domainPath],
        "preferredEntityTypes": [
            term.model_dump(mode="json") for term in manifest.ontology.entityTypes
        ],
        "preferredRelationTypes": [
            term.model_dump(mode="json") for term in manifest.ontology.relationTypes
        ],
    }
    return f"{EXTRACTION_PROMPT}\n\nPinned domain and preferred ontology:\n" + json.dumps(
        context, ensure_ascii=False, separators=(",", ":"), sort_keys=True
    )


def _extraction_schema() -> JsonObject:
    return {
        "name": "scientific_graph_extraction",
        "strict": True,
        "schema": {
            "type": "object",
            "properties": {
                "entities": {
                    "type": "array",
                    "items": {
                        "type": "object",
                        "properties": {
                            "localId": {"type": "string"},
                            "name": {"type": "string"},
                            "type": {"type": "string"},
                            "aliases": {"type": "array", "items": {"type": "string"}},
                            "mentionQuote": {"type": "string"},
                        },
                        "required": ["localId", "name", "type", "aliases", "mentionQuote"],
                        "additionalProperties": False,
                    },
                },
                "claims": {
                    "type": "array",
                    "items": {
                        "type": "object",
                        "properties": {
                            "localId": {"type": "string"},
                            "subjectLocalId": {"type": "string"},
                            "predicate": {"type": "string"},
                            "objectLocalId": {"type": "string"},
                            "evidenceQuote": {"type": "string"},
                            "polarity": {"type": "string"},
                            "modality": {"type": "string"},
                            "context": {"type": "string"},
                            "qualifiers": {
                                "type": "array",
                                "items": {
                                    "type": "object",
                                    "properties": {
                                        "name": {"type": "string"},
                                        "value": {"type": "string"},
                                    },
                                    "required": ["name", "value"],
                                    "additionalProperties": False,
                                },
                            },
                            "status": {
                                "type": "string",
                                "enum": ["ACCEPTED", "NEEDS_REVIEW"],
                            },
                            "judge": {
                                "type": "object",
                                "properties": {
                                    key: {"type": "number", "minimum": 0, "maximum": 1}
                                    for key in ("grammar", "attribution", "evidence", "context")
                                },
                                "required": ["grammar", "attribution", "evidence", "context"],
                                "additionalProperties": False,
                            },
                        },
                        "required": [
                            "localId",
                            "subjectLocalId",
                            "predicate",
                            "objectLocalId",
                            "evidenceQuote",
                            "polarity",
                            "modality",
                            "context",
                            "qualifiers",
                            "status",
                            "judge",
                        ],
                        "additionalProperties": False,
                    },
                },
            },
            "required": ["entities", "claims"],
            "additionalProperties": False,
        },
    }
