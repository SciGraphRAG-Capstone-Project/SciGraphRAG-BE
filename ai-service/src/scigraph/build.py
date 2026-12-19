"""`scigraph build`: K0-K8.2 up to the checked artifact (Neo4j import is a separate command)."""

from __future__ import annotations

import json
import platform
import sys
import time
from collections.abc import Callable
from dataclasses import dataclass, field
from importlib import metadata
from pathlib import Path
from typing import Any

import numpy as np

from scigraph import __version__, ids
from scigraph.claims import KeySource, LemmatizerKeys, assemble_claims
from scigraph.config import Config, config_hash, resolve_output_dir, resolve_run_id
from scigraph.embed.encoder import Encoder, load_encoder
from scigraph.embed.representations import build_embeddings, load_previous, representation_items
from scigraph.extract.ner import cached_ner_names, run_ner
from scigraph.extract.openie import run_openie
from scigraph.io.artifact import (
    FILES,
    GRAPH_FILE,
    SCHEMA_VERSION,
    ArtifactInvalid,
    ValidationIssue,
    compute_summaries,
    load_artifact,
    write_json_atomic,
    write_jsonl_atomic,
    write_npy_atomic,
)
from scigraph.io.datasets import DatasetLoad, load_dataset, passages_sha256, split_ids
from scigraph.llm.ollama_client import OllamaClient, Transport
from scigraph.llm.prompts import load_prompt
from scigraph.models import ErrorRecord, Sentence
from scigraph.predicate_keys import (
    KEYS_FILE,
    TEXTS_FILE,
    DockerKeyRunner,
    KeyRunner,
    PrecomputedKeys,
    PredicateKeyError,
    write_relation_texts,
)
from scigraph.resolve import resolve_entities
from scigraph.text.chunking import chunk_corpus, embed_sentences, split_corpus_sentences
from scigraph.text.lemma import Lemmatizer, load_lemmatizer


@dataclass
class BuildOutcome:
    output_dir: Path
    run_id: str
    config_hash: str
    kg_hash: str | None = None
    skipped: bool = False
    summaries: dict[str, Any] = field(default_factory=dict)
    issues: list[ValidationIssue] = field(default_factory=list)
    timings: dict[str, float] = field(default_factory=dict)

    @property
    def ok(self) -> bool:
        return not self.issues


class BuildStopped(Exception):
    """K0 refused to start (spaCy model version missing or different, Docker image missing, ...)."""

    def __init__(self, code: str, message: str) -> None:
        super().__init__(f"{code}: {message}")
        self.code = code


def _versions() -> dict[str, str]:
    found = {"python": platform.python_version(), "scigraph": __version__}
    for package in (
        "numpy",
        "pydantic",
        "torch",
        "sentence-transformers",
        "spacy-lookups-data",
        "python-dateutil",
        "neo4j",
    ):
        try:
            found[package] = metadata.version(package)
        except metadata.PackageNotFoundError:
            continue
    return found


def _stderr(message: str) -> None:
    print(message, file=sys.stderr, flush=True)


def build(
    config: Config,
    *,
    force: bool = False,
    encoder: Encoder | None = None,
    transport: Transport | None = None,
    lemmatizer: Lemmatizer | None = None,
    key_runner: KeyRunner | None = None,
    source_loader: Callable[[], DatasetLoad] | None = None,
    log: Callable[[str], None] = _stderr,
) -> BuildOutcome:
    """Tests pass fakes for the encoder, the Ollama transport and the spaCy runner; without them
    the real BGE, Ollama and the spaCy Docker image are used."""
    timings: dict[str, float] = {}
    clock = time.perf_counter()

    def step(name: str) -> None:
        nonlocal clock
        now = time.perf_counter()
        timings[name] = round(now - clock, 3)
        clock = now

    # K0 -------------------------------------------------------------------------------------
    chash = config_hash(config)
    run_id = resolve_run_id(config)
    output_dir = resolve_output_dir(config)
    outcome = BuildOutcome(output_dir=output_dir, run_id=run_id, config_hash=chash)
    graph_path = output_dir / GRAPH_FILE
    run_config_path = output_dir / FILES["run_config"]
    if config.spacy.version is None:
        raise BuildStopped("SPACY_VERSION_MISSING", "chưa khai báo phiên bản spaCy model")
    if graph_path.is_file() and run_config_path.is_file() and not force:
        previous = json.loads(run_config_path.read_text(encoding="utf-8"))
        if previous.get("config_hash") == chash:
            log(f"[K0] đã có kết quả: {graph_path} (config_hash {chash[:12]}); use --force")
            outcome.skipped = True
            return outcome
    if not config.data.shared_kg:
        # D-K9-4: every experiment uses one shared KG; per-question KGs do not exist.
        raise NotImplementedError("data.shared_kg=false is not implemented (docs/DECISIONS.md)")
    output_dir.mkdir(parents=True, exist_ok=True)
    ner_prompt = load_prompt(config.ner.prompt_version)
    openie_prompt = load_prompt(config.openie.prompt_version)
    in_process_keys: LemmatizerKeys | None = None
    if config.claims.lemmatizer == "spacy_docker":
        # D-ENV-1: fail here, before any LLM call, when Docker or the image is missing.
        key_runner = key_runner or DockerKeyRunner(config.claims.docker_image, config.spacy.model)
        try:
            lemmatizer_info = key_runner.prepare()
        except PredicateKeyError as exc:
            raise BuildStopped("PREDICATE_KEYS_UNAVAILABLE", str(exc)) from exc
    else:
        lemmatizer = lemmatizer or load_lemmatizer(config.claims.lemmatizer, config.spacy.model)
        in_process_keys = LemmatizerKeys(lemmatizer)
        lemmatizer_info = {"name": lemmatizer.name, "version": lemmatizer.version}
        lemmatizer_info.update(getattr(lemmatizer, "info", {}) or {})
    _check_spacy_version(config, lemmatizer_info, log)
    if encoder is None:
        e = config.embedding
        encoder = load_encoder(
            e.model,
            e.revision,
            device=e.device,
            batch_size=e.batch_size,
            normalize=e.normalize,
            max_tokens=e.max_tokens,
        )
    run_config: dict[str, Any] = {
        "schema_version": SCHEMA_VERSION,
        "run_id": run_id,
        "config_hash": chash,
        "config": config.as_dict(),
        "prompt_hashes": {**ner_prompt.hashes, **openie_prompt.hashes},
        "spacy": {"model": config.spacy.model, "version": config.spacy.version},
        "lemmatizer": lemmatizer_info,
        "encoder": {
            "model": encoder.model_id,
            "revision": encoder.revision,
            "dimension": encoder.dimension,
        },
        "versions": _versions(),
    }
    write_json_atomic(run_config_path, run_config, pretty=True)
    step("k0_init")
    log(f"[K0] run {run_id} -> {output_dir}")
    return _run(
        config,
        outcome,
        run_config,
        encoder,
        transport,
        in_process_keys,
        key_runner,
        lemmatizer_info,
        ner_prompt,
        openie_prompt,
        source_loader,
        step,
        timings,
        log,
    )


def _check_spacy_version(
    config: Config, lemmatizer_info: dict[str, Any], log: Callable[[str], None]
) -> None:
    """K0.4: the installed spaCy model must have the configured version (D-ENV-1)."""
    installed = lemmatizer_info.get("spacy_model_version")
    if installed is None:
        # claims.lemmatizer: lookup (fallback / tests) has no spaCy model to compare.
        log(f"[K0] lemmatizer {lemmatizer_info.get('name')!r}: no spaCy model version to check")
        return
    if str(installed) != str(config.spacy.version):
        raise BuildStopped(
            "SPACY_VERSION_MISMATCH",
            f"spaCy model {config.spacy.model} {installed} != spacy.version {config.spacy.version}",
        )


def _run(
    config: Config,
    outcome: BuildOutcome,
    run_config: dict[str, Any],
    encoder: Encoder,
    transport: Transport | None,
    in_process_keys: LemmatizerKeys | None,
    key_runner: KeyRunner | None,
    lemmatizer_info: dict[str, Any],
    ner_prompt,
    openie_prompt,
    source_loader: Callable[[], DatasetLoad] | None,
    step: Callable[[str], None],
    timings: dict[str, float],
    log: Callable[[str], None],
) -> BuildOutcome:
    output_dir = outcome.output_dir
    run_config_path = output_dir / FILES["run_config"]
    graph_path = output_dir / GRAPH_FILE

    # K1 -------------------------------------------------------------------------------------
    load = source_loader() if source_loader is not None else load_dataset(
        Path(config.data.path),
        config.data.dataset,
        start_index=config.data.start_index,
        limit=config.data.limit,
        only_ids=(
            split_ids(Path(config.data.split_file), config.data.split)
            if config.data.split_file
            else None
        ),
    )
    write_jsonl_atomic(output_dir / FILES["questions"], load.questions)
    write_jsonl_atomic(output_dir / FILES["gold"], load.gold)
    sources = load.sources
    run_config["kg_mode"] = "shared"
    run_config["passages"] = {
        "records": load.records_read,
        "count": len(sources),
        "sha256": passages_sha256(sources),
    }
    write_json_atomic(run_config_path, run_config, pretty=True)
    step("k1_read")
    skipped = (
        f", {load.skipped_unanswerable} unanswerable skipped" if load.skipped_unanswerable else ""
    )
    log(f"[K1] {load.records_read} records -> {len(sources)} sources{skipped}")

    # K2 -------------------------------------------------------------------------------------
    sentences = split_corpus_sentences(
        sources,
        max_sentence_bytes=(
            config.embedding.max_tokens - 2 if config.data.path == "product-pdf" else None
        ),
    )
    vectors = _sentence_vectors(
        output_dir, outcome.config_hash, run_config["passages"]["sha256"],
        sentences, encoder, cache=config.data.path == "product-pdf",
    )
    chunking = chunk_corpus(sources, sentences, vectors, config.chunking, config.embedding)
    write_json_atomic(output_dir / FILES["chunk_stats"], chunking.stats, pretty=True)
    chunks = chunking.chunks
    step("k2_chunking")
    log(f"[K2] {len(sentences)} sentences -> {len(chunks)} chunks")

    # K3 -------------------------------------------------------------------------------------
    client = OllamaClient(config.llm, cache_dir=Path(config.llm.cache_dir), transport=transport)
    ner = run_ner(
        sources, chunks, sentences, client, ner_prompt, concurrency=config.llm.concurrency
    )
    step("k3_ner")
    log(f"[K3] {len(ner.mentions)} mentions")

    # K4 -------------------------------------------------------------------------------------
    oie = run_openie(
        sources,
        chunks,
        sentences,
        ner.mentions,
        client,
        openie_prompt,
        max_candidates=config.openie.max_antecedent_candidates,
        include_first_name=config.openie.include_first_name,
        concurrency=config.llm.concurrency,
    )
    relations = oie.raw_relations
    step("k4_openie")
    with_pronoun = sum(
        r.subject_pronoun is not None or r.object_pronoun is not None for r in relations
    )
    log(
        f"[K4] {len(relations)} relations ({with_pronoun} with a replaced pronoun), "
        f"{len(oie.evidence)} evidence spans"
    )

    # predicate_key for K6 -------------------------------------------------------------------
    keys: KeySource
    if in_process_keys is not None:
        keys = in_process_keys
    else:
        assert key_runner is not None
        texts_path, keys_path = output_dir / TEXTS_FILE, output_dir / KEYS_FILE
        texts = write_relation_texts(texts_path, (r.relation_text for r in relations))
        keys_path.unlink(missing_ok=True)  # never read a file left over from an earlier run
        key_runner.run(texts_path, keys_path)
        precomputed = PrecomputedKeys.load(keys_path, texts)
        run_config["lemmatizer"] = {**lemmatizer_info, **precomputed.describe()}
        write_json_atomic(run_config_path, run_config, pretty=True)
        keys = precomputed
        step("k6_predicate_keys")
        log(f"[K6] {len(texts)} relation texts -> {KEYS_FILE} (spaCy container)")

    # K5 -------------------------------------------------------------------------------------
    cached_names = None
    if config.resolution.title_name_alias:  # K5.4c input: cache only, no LLM call (D-M29d-1)
        alias_prompt = load_prompt(config.resolution.title_name_alias_prompt)
        cached_names, missing = cached_ner_names(sources, chunks, sentences, client, alias_prompt)
        log(
            f"[K5.4c] {alias_prompt.version} from cache: {len(cached_names)}/{len(chunks)} chunks"
            f" ({len(missing)} without a cached answer: {missing[:5]})"
        )
    resolution = resolve_entities(
        sources, ner.mentions, relations, encoder, config.resolution, cached_names
    )
    step("k5_resolve")
    log(f"[K5] {len(resolution.entities)} entities, {len(resolution.synonym_edges)} synonym edges")
    if resolution.title_name_stats:
        log(f"[K5.4c] {resolution.title_name_stats}")

    # K6 -------------------------------------------------------------------------------------
    claim_result = assemble_claims(relations, resolution.mention_entity, keys)
    claims = claim_result.claims
    step("k6_claims")
    log(f"[K6] {len(claims)} claims")

    # K7 -------------------------------------------------------------------------------------
    items = representation_items(
        resolution.entities,
        claims,
        {e.evidence_id: e for e in oie.evidence},
        chunks,
        max_facts=config.profile.max_facts,
        chunk_embed_mode=config.vectors.chunk_embed_mode,
        sentences=sentences,
        sources=sources,
        encoder=encoder,
        max_tokens=config.embedding.max_tokens,
    )
    embeddings = build_embeddings(
        items, encoder, load_previous(output_dir), max_tokens=config.embedding.max_tokens
    )
    step("k7_embed")

    # K8 -------------------------------------------------------------------------------------
    errors: list[ErrorRecord] = [
        *load.errors,
        *chunking.errors,
        *ner.errors,
        *oie.errors,
        *resolution.errors,
        *claim_result.errors,
    ]
    lists: dict[str, list[Any]] = {
        "sources": sources,
        "sentences": sentences,
        "chunks": chunks,
        "mentions": ner.mentions,
        "raw_relations": relations,
        "evidence": oie.evidence,
        "entities": resolution.entities,
        "synonym_edges": resolution.synonym_edges,
        "claims": claims,
        "errors": errors,
    }
    summaries = compute_summaries(
        lists, resolution.events, resolution.synonym_events, embeddings.active(), client.summary()
    )
    graph = {
        "schema_version": SCHEMA_VERSION,
        "run_id": outcome.run_id,
        "config_hash": outcome.config_hash,
        **{
            name: [item.model_dump(mode="json") for item in values]
            for name, values in lists.items()
        },
        "summaries": summaries,
    }
    write_jsonl_atomic(
        output_dir / FILES["resolution_events"],
        [{"event_type": "resolution", **e.model_dump(mode="json")} for e in resolution.events]
        + [
            {"event_type": "synonym", **e.model_dump(mode="json")}
            for e in resolution.synonym_events
        ],
    )
    write_jsonl_atomic(output_dir / FILES["llm_outputs"], ner.logs + oie.logs)
    write_npy_atomic(output_dir / FILES["embeddings"], embeddings.vectors)
    write_jsonl_atomic(output_dir / FILES["embeddings_index"], embeddings.index_rows())
    write_json_atomic(graph_path, graph)
    # kg_hash = sha256(extracted_graph.json) = Artifact.sha256 = ImportRun.artifact_sha256 in Neo4j.
    outcome.kg_hash = ids.sha256_bytes(graph_path.read_bytes())
    run_config["kg_hash"] = outcome.kg_hash
    write_json_atomic(run_config_path, run_config, pretty=True)
    step("k8_write")
    try:
        load_artifact(output_dir)
    except ArtifactInvalid as exc:
        outcome.issues = exc.issues
    step("k8_validate")
    outcome.summaries = summaries
    outcome.timings = timings
    log(f"[K8] artifact written; checks {'passed' if outcome.ok else 'FAILED'}")
    return outcome


def _sentence_vectors(
    output_dir: Path,
    config_hash: str,
    passages_hash: str,
    sentences: list[Sentence],
    encoder: Encoder,
    *,
    cache: bool,
) -> np.ndarray:
    """Reuse K2 embeddings only when the exact inputs and vector file still match."""
    if not cache:
        return embed_sentences(sentences, encoder)
    vector_path = output_dir / "k2-sentence-vectors.npy"
    marker_path = output_dir / "k2-sentence-vectors.json"
    identity = {
        "configHash": config_hash,
        "passagesHash": passages_hash,
        "sentenceIdsHash": ids.sha256_text(
            ids.canonical_json([sentence.sentence_id for sentence in sentences])
        ),
    }
    if marker_path.is_file() and vector_path.is_file():
        try:
            marker = json.loads(marker_path.read_text(encoding="utf-8"))
            if all(marker.get(key) == value for key, value in identity.items()):
                if marker.get("vectorSha256") == ids.sha256_bytes(vector_path.read_bytes()):
                    vectors = np.load(vector_path, allow_pickle=False)
                    if vectors.shape == (len(sentences), encoder.dimension):
                        return vectors
        except (OSError, ValueError, TypeError):
            pass
    vectors = embed_sentences(sentences, encoder)
    write_npy_atomic(vector_path, vectors)
    write_json_atomic(
        marker_path,
        {**identity, "vectorSha256": ids.sha256_bytes(vector_path.read_bytes())},
    )
    return vectors
