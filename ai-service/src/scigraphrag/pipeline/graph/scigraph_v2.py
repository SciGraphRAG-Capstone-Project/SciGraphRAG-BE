"""Product-scoped SciGraph K3-K7 adapter over verified Project PDF chunks.

K0-K2 are supplied by the immutable Core manifest and the existing Docling chunk
artifacts. This module does not consume benchmark questions or ontology vocabulary.
"""

from __future__ import annotations

import json
import re
import unicodedata
from dataclasses import dataclass, replace
from hashlib import sha256
from typing import TYPE_CHECKING, Any
from uuid import NAMESPACE_URL, UUID, uuid5

from scigraphrag.application.dto.graph_build_message import BuildPaperInput, GraphBuildManifest
from scigraphrag.application.ports.outbound.artifact_store import ArtifactIntegrityError
from scigraphrag.application.ports.outbound.model_provider import (
    ChatMessage,
    StructuredGenerationRequest,
)
from scigraphrag.pipeline.graph.build import (
    BuildGraphPackage,
    GraphAuxEmbedding,
    GraphClaim,
    GraphEntity,
    GraphEntityMention,
    GraphEvidence,
    TripleEmbedding,
    _canonical_hash,
    _chunks,
    _required_int,
    _required_text,
)
from scigraphrag.pipeline.source.artifact import JsonObject

if TYPE_CHECKING:
    from scigraphrag.pipeline.graph.build import GraphExtractor

_PRONOUNS = frozenset(
    "he she it they his her hers its their him them himself herself itself themselves".split()
)
_NEGATIONS = frozenset({"not", "never", "no"})


@dataclass(frozen=True, slots=True)
class _Mention:
    mention_id: UUID
    paper: BuildPaperInput
    chunk: JsonObject
    name: str
    start: int
    end: int


@dataclass(frozen=True, slots=True)
class _Relation:
    paper: BuildPaperInput
    chunk: JsonObject
    subject: _Mention
    object: _Mention
    predicate: str
    quote: str
    quote_start: int


def _name_key(value: str) -> str:
    return " ".join(unicodedata.normalize("NFKC", value).upper().split())


def _predicate_key(value: str) -> str:
    return " ".join(unicodedata.normalize("NFKC", value).casefold().split())


def _schema(name: str, fields: dict[str, Any]) -> JsonObject:
    return {
        "name": name,
        "strict": True,
        "schema": {
            "type": "object",
            "properties": fields,
            "required": list(fields),
            "additionalProperties": False,
        },
    }


_NER_SCHEMA = _schema(
    "scigraph_k3_ner_v2",
    {
        "mentions": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {
                    "surface": {"type": "string"},
                    "occurrence": {"type": "integer"},
                },
                "required": ["surface", "occurrence"],
                "additionalProperties": False,
            },
        }
    },
)
_OPENIE_SCHEMA = _schema(
    "scigraph_k4_openie_v3",
    {
        "relations": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {
                    "subject": {"type": "string"},
                    "object": {"type": "string"},
                    "relation_text": {"type": "string"},
                    "evidence_quote": {"type": "string"},
                    "subject_pronoun": {"type": ["string", "null"]},
                    "object_pronoun": {"type": ["string", "null"]},
                },
                "required": [
                    "subject",
                    "object",
                    "relation_text",
                    "evidence_quote",
                    "subject_pronoun",
                    "object_pronoun",
                ],
                "additionalProperties": False,
            },
        }
    },
)


def _stage(
    extractor: GraphExtractor,
    manifest: GraphBuildManifest,
    manifest_hash: str,
    paper: BuildPaperInput,
    chunk: JsonObject,
    stage: str,
    system: str,
    user: str,
    schema: JsonObject,
) -> JsonObject:
    chunk_id = _required_text(chunk, "chunkId")
    key = (
        f"projects/{manifest.projectId}/graph-builds/{manifest.buildId}/scigraph-v2/"
        f"{stage}/{paper.paperId}/{sha256(chunk_id.encode()).hexdigest()}.json"
    )
    identity: JsonObject = {
        "stage": stage,
        "manifestSha256": manifest_hash,
        "chunkSha256": _canonical_hash(chunk),
        "contractSha256": _canonical_hash({"system": system, "user": user, "schema": schema}),
    }
    checkpoint = extractor._checkpoints
    if checkpoint is not None:
        cached = checkpoint.get_json_if_exists_verified(key)
        if cached is not None:
            if any(cached.get(field) != value for field, value in identity.items()):
                raise ArtifactIntegrityError(f"SciGraph {stage} checkpoint identity differs")
            result = cached.get("result")
            if not isinstance(result, dict) or cached.get("resultSha256") != _canonical_hash(
                result
            ):
                raise ArtifactIntegrityError(f"SciGraph {stage} checkpoint checksum is invalid")
            return result
    generated = extractor._llm.generate_structured(
        StructuredGenerationRequest(
            messages=(
                ChatMessage(role="system", content=system),
                ChatMessage(role="user", content=user),
            ),
            json_schema=schema,
            max_output_tokens=extractor._llm_max_output_tokens,
        )
    ).value
    if checkpoint is not None:
        checkpoint.put_json(
            key, {**identity, "resultSha256": _canonical_hash(generated), "result": generated}
        )
    return generated


def _mentions(
    extractor: GraphExtractor,
    manifest: GraphBuildManifest,
    manifest_hash: str,
    paper: BuildPaperInput,
    chunk: JsonObject,
) -> tuple[_Mention, ...]:
    text = _required_text(chunk, "text")
    result = _stage(
        extractor,
        manifest,
        manifest_hash,
        paper,
        chunk,
        "k3",
        "SciGraph K3: identify explicit named entities and values in the chunk. "
        "Return each exact surface and its one-based occurrence number. "
        "Do not emit pronouns, generic nouns, types, or inferred entities.",
        text,
        _NER_SCHEMA,
    )
    items = result.get("mentions")
    if not isinstance(items, list):
        raise ValueError("SciGraph K3 response lacks mentions")
    found: dict[tuple[int, int], _Mention] = {}
    for item in items:
        if not isinstance(item, dict):
            continue
        surface, occurrence = item.get("surface"), item.get("occurrence")
        if (
            not isinstance(surface, str)
            or not surface.strip()
            or not isinstance(occurrence, int)
            or isinstance(occurrence, bool)
            or occurrence < 1
            or surface.casefold().strip() in _PRONOUNS
        ):
            continue
        spans = list(re.finditer(r"(?<!\w)" + re.escape(surface) + r"(?!\w)", text))
        if occurrence > len(spans):
            continue
        span = spans[occurrence - 1]
        mention = _Mention(
            uuid5(
                NAMESPACE_URL,
                f"{manifest.buildId}:{paper.paperId}:{chunk['chunkId']}:mention:{span.start()}:{span.end()}",
            ),
            paper,
            chunk,
            text[span.start() : span.end()],
            span.start(),
            span.end(),
        )
        found[(span.start(), span.end())] = mention
    return tuple(sorted(found.values(), key=lambda item: (item.start, item.end)))


def _relations(
    extractor: GraphExtractor,
    manifest: GraphBuildManifest,
    manifest_hash: str,
    paper: BuildPaperInput,
    chunk: JsonObject,
    mentions: tuple[_Mention, ...],
    prior: tuple[_Mention, ...],
) -> tuple[_Relation, ...]:
    if not mentions:
        return ()
    text = _required_text(chunk, "text")
    current = {f"m{i}": mention for i, mention in enumerate(mentions, 1)}
    used = {_name_key(mention.name) for mention in mentions}
    candidates: list[_Mention] = []
    for mention in reversed(prior):
        key = _name_key(mention.name)
        if key not in used and len(candidates) < 8:
            candidates.append(mention)
            used.add(key)
    antecedents = {f"a{i}": mention for i, mention in enumerate(reversed(candidates), 1)}
    local = {**current, **antecedents}
    current_json = json.dumps(
        {key: value.name for key, value in current.items()}, ensure_ascii=False
    )
    prior_json = json.dumps(
        {key: value.name for key, value in antecedents.items()}, ensure_ascii=False
    )
    result = _stage(
        extractor,
        manifest,
        manifest_hash,
        paper,
        chunk,
        "k4",
        "SciGraph K4 OpenIE: extract only explicit binary relations. Endpoints must be IDs "
        "from the supplied mentions or prior names. Resolve a pronoun to its named antecedent "
        "in this same call and copy the exact pronoun into the corresponding pronoun field. "
        "A prior-name endpoint requires a pronoun in the chunk. Quote exact source text. "
        "No ontology types, relation list, inference, or judge scores.",
        f"Current chunk: {text}\nCurrent mentions: {current_json}\nPrior names: {prior_json}",
        _OPENIE_SCHEMA,
    )
    items = result.get("relations")
    if not isinstance(items, list):
        raise ValueError("SciGraph K4 response lacks relations")
    relations: list[_Relation] = []
    seen: set[tuple[UUID, UUID, str, int]] = set()
    for item in items:
        if not isinstance(item, dict):
            continue
        subject_id, object_id = item.get("subject"), item.get("object")
        if not isinstance(subject_id, str) or not isinstance(object_id, str):
            continue
        subject, object_ = local.get(subject_id), local.get(object_id)
        predicate, quote = item.get("relation_text"), item.get("evidence_quote")
        if (
            subject is None
            or object_ is None
            or subject.mention_id == object_.mention_id
            or not isinstance(predicate, str)
            or not predicate.strip()
            or not isinstance(quote, str)
            or not quote.strip()
        ):
            continue
        quote_start = text.find(quote)
        if quote_start < 0:
            continue
        invalid_pronoun = False
        for field, endpoint_id in (
            ("subject_pronoun", subject_id),
            ("object_pronoun", object_id),
        ):
            pronoun = item.get(field)
            if endpoint_id.startswith("a") and (
                not isinstance(pronoun, str)
                or not re.search(r"(?<!\w)" + re.escape(pronoun) + r"(?!\w)", text, re.I)
            ):
                invalid_pronoun = True
        if invalid_pronoun:
            continue
        relation_key = (
            subject.mention_id,
            object_.mention_id,
            _predicate_key(predicate),
            quote_start,
        )
        if relation_key not in seen:
            seen.add(relation_key)
            relations.append(
                _Relation(paper, chunk, subject, object_, predicate.strip(), quote, quote_start)
            )
    return tuple(relations)


def _canonical_names(mentions: tuple[_Mention, ...]) -> dict[UUID, str]:
    by_paper: dict[UUID, set[str]] = {}
    for mention in mentions:
        by_paper.setdefault(mention.paper.paperId, set()).add(_name_key(mention.name))
    result: dict[UUID, str] = {}
    for mention in mentions:
        key = _name_key(mention.name)
        if " " not in key:
            matching = {
                full
                for full in by_paper[mention.paper.paperId]
                if full != key and full.endswith(" " + key)
            }
            if len(matching) == 1:
                key = next(iter(matching))
        result[mention.mention_id] = key
    return result


def _evidence(
    manifest: GraphBuildManifest,
    paper: BuildPaperInput,
    chunk: JsonObject,
    text: str,
    relative: int,
    label: str,
) -> GraphEvidence:
    chunk_id = _required_text(chunk, "chunkId")
    start = _required_int(chunk, "startOffset") + relative
    pages, sections = chunk.get("pageNumbers"), chunk.get("sectionPath")
    return GraphEvidence(
        uuid5(
            NAMESPACE_URL,
            f"{manifest.buildId}:{paper.paperId}:{chunk_id}:{label}:{relative}:{text}",
        ),
        paper.paperId,
        paper.processing.runId,
        chunk_id,
        text,
        sha256(text.encode()).hexdigest(),
        pages[0] if isinstance(pages, list) and pages and isinstance(pages[0], int) else None,
        sections[-1]
        if isinstance(sections, list) and sections and isinstance(sections[-1], str)
        else None,
        start,
        start + len(text),
    )


def _embed(extractor: GraphExtractor, texts: tuple[str, ...]) -> tuple[tuple[float, ...], ...]:
    vectors: list[tuple[float, ...]] = []
    for index in range(0, len(texts), 32):
        batch = texts[index : index + 32]
        result = extractor._embeddings.embed(batch)
        if len(result.vectors) != len(batch):
            raise ValueError("SciGraph K7 vector completeness gate failed")
        vectors.extend(result.vectors)
    if vectors and len({len(vector) for vector in vectors}) != 1:
        raise ValueError("SciGraph K7 embedding dimensions are inconsistent")
    return tuple(vectors)


def build_scigraph_v2(
    extractor: GraphExtractor,
    manifest: GraphBuildManifest,
    manifest_hash: str,
    chunk_artifacts: tuple[JsonObject, ...],
) -> BuildGraphPackage:
    if len(chunk_artifacts) != len(manifest.papers):
        raise ValueError("one verified chunk artifact is required per manifest Paper")
    all_mentions: list[_Mention] = []
    all_relations: list[_Relation] = []
    chunks: list[JsonObject] = []
    for paper, artifact in zip(manifest.papers, chunk_artifacts, strict=True):
        extractor._validate_artifact(manifest, paper, artifact)
        prior: list[_Mention] = []
        for chunk in _chunks(artifact):
            chunks.append(chunk)
            mentions = _mentions(extractor, manifest, manifest_hash, paper, chunk)
            all_mentions.extend(mentions)
            all_relations.extend(
                _relations(extractor, manifest, manifest_hash, paper, chunk, mentions, tuple(prior))
            )
            prior.extend(mentions)
    active_ids = {
        mention.mention_id
        for relation in all_relations
        for mention in (relation.subject, relation.object)
    }
    active = tuple(mention for mention in all_mentions if mention.mention_id in active_ids)
    names = _canonical_names(active)
    canonical_display = {_name_key(mention.name): mention.name for mention in reversed(active)}
    entities: dict[str, GraphEntity] = {}
    mention_entity: dict[UUID, GraphEntity] = {}
    for mention in active:
        key = names[mention.mention_id]
        entity = entities.get(key)
        if entity is None:
            entity = GraphEntity(
                uuid5(
                    NAMESPACE_URL, f"{manifest.projectId}:{manifest.buildId}:scigraph-entity:{key}"
                ),
                canonical_display.get(key, mention.name),
                "",
                (),
            )
        elif mention.name != entity.canonical_name:
            entity = replace(entity, aliases=tuple(sorted({*entity.aliases, mention.name})))
        entities[key] = entity
        mention_entity[mention.mention_id] = entity
    evidence: dict[UUID, GraphEvidence] = {}
    entity_mentions: list[GraphEntityMention] = []
    for mention in active:
        item = _evidence(
            manifest, mention.paper, mention.chunk, mention.name, mention.start, "mention"
        )
        entity_mentions.append(
            GraphEntityMention(mention_entity[mention.mention_id].entity_id, item)
        )
    grouped: dict[tuple[UUID, str, UUID], list[tuple[_Relation, GraphEvidence]]] = {}
    rejected = 0
    for relation in all_relations:
        subject = mention_entity[relation.subject.mention_id]
        object_ = mention_entity[relation.object.mention_id]
        if subject.entity_id == object_.entity_id:
            rejected += 1
            continue
        item = _evidence(
            manifest, relation.paper, relation.chunk, relation.quote, relation.quote_start, "claim"
        )
        evidence[item.evidence_id] = item
        grouped.setdefault(
            (subject.entity_id, _predicate_key(relation.predicate), object_.entity_id), []
        ).append((relation, item))
    claims: list[GraphClaim] = []
    triple_texts: list[str] = []
    for (subject_id, key, object_id), members in sorted(
        grouped.items(), key=lambda row: str(row[0])
    ):
        relation, first = members[0]
        claim_id = uuid5(
            NAMESPACE_URL, f"{manifest.buildId}:scigraph-claim:{subject_id}:{key}:{object_id}"
        )
        evidence_ids = tuple(dict.fromkeys(item.evidence_id for _, item in members))
        claims.append(
            GraphClaim(
                claim_id,
                subject_id,
                object_id,
                relation.predicate,
                "",
                "",
                {},
                "",
                1.0,
                "ACCEPTED",
                True,
                True,
                first.evidence_id,
                evidence_ids,
                key,
            )
        )
        subject_name = mention_entity[relation.subject.mention_id].canonical_name
        object_name = mention_entity[relation.object.mention_id].canonical_name
        triple_texts.append(
            "\n".join(
                (
                    "[TRIPLE_CONTEXT v2]",
                    f"subject: {subject_name}",
                    f"predicate: {relation.predicate}",
                    f"predicate_key: {key}",
                    f"object: {object_name}",
                    f"llm_quote: {relation.quote}",
                    f"evidence: {first.text}",
                )
            )
        )
    triples = tuple(
        TripleEmbedding(
            uuid5(NAMESPACE_URL, f"triple-context-v2:{claim.claim_id}"),
            claim.claim_id,
            sha256(text.encode()).hexdigest(),
            text,
            vector,
        )
        for claim, text, vector in zip(
            claims, triple_texts, _embed(extractor, tuple(triple_texts)), strict=True
        )
    )
    by_id = {entity.entity_id: entity for entity in entities.values()}
    facts: dict[UUID, list[GraphClaim]] = {entity_id: [] for entity_id in by_id}
    for claim in claims:
        if not (_NEGATIONS & set(claim.predicate_key.split())):
            facts[claim.subject_entity_id].append(claim)
            facts[claim.object_entity_id].append(claim)
    representations: list[tuple[str, str, str, str]] = []
    for entity in sorted(entities.values(), key=lambda item: str(item.entity_id)):
        profile = "\n".join(
            (
                "[ENTITY_PROFILE v3]",
                f"name: {entity.canonical_name}",
                f"aliases: {'; '.join(entity.aliases)}",
                "facts:",
                *(
                    f"- {by_id[claim.subject_entity_id].canonical_name} {claim.predicate} "
                    f"{by_id[claim.object_entity_id].canonical_name}"
                    for claim in facts[entity.entity_id][:8]
                ),
            )
        )
        representations.append(
            ("ENTITY_PROFILE", "entity-profile-v3", str(entity.entity_id), profile)
        )
        name = "; ".join((entity.canonical_name, *entity.aliases))
        representations.append(("ENTITY_NAME", "entity-name-v1", str(entity.entity_id), name))
    for chunk in chunks:
        representations.append(
            (
                "CHUNK_TEXT",
                "chunk-text-v1-truncate",
                _required_text(chunk, "chunkId"),
                _required_text(chunk, "text"),
            )
        )
    vectors = _embed(extractor, tuple(item[3] for item in representations))
    auxiliary = tuple(
        GraphAuxEmbedding(
            uuid5(NAMESPACE_URL, f"{manifest.buildId}:{kind}:{owner_id}:{version}"),
            owner_id,
            kind,
            version,
            sha256(text.encode()).hexdigest(),
            text,
            vector,
        )
        for (kind, version, owner_id, text), vector in zip(representations, vectors, strict=True)
    )
    return BuildGraphPackage(
        manifest.projectId,
        manifest.buildId,
        manifest_hash,
        manifest.pipelineConfigId,
        tuple(sorted(entities.values(), key=lambda item: str(item.entity_id))),
        tuple(sorted(evidence.values(), key=lambda item: str(item.evidence_id))),
        tuple(sorted(claims, key=lambda item: str(item.claim_id))),
        triples,
        dict(manifest.scientificConfig),
        tuple(sorted(entity_mentions, key=lambda item: str(item.evidence.evidence_id))),
        rejected_claim_count=rejected,
        auxiliary_embeddings=auxiliary,
    )
