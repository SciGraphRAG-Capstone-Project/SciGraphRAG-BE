"""Run the unmodified SciGraph online algorithm against a Project build artifact."""

from __future__ import annotations

from pathlib import Path
from tempfile import TemporaryDirectory
from typing import Any
from uuid import NAMESPACE_URL, uuid5

from scigraph.embed.encoder import load_encoder
from scigraph.llm.ollama_client import OllamaClient
from scigraph.online.config import OnlineConfig, prepare_run
from scigraph.online.pipeline import OnlinePipeline, QuestionOutput
from scigraph.online.scope import load_scope
from scigraph.online.vectors import BGEQueryEncoder
from scigraphrag.application.dto.graph_api import JsonObject, QaRequest
from scigraphrag.infrastructure.object_storage.s3_artifact_store import S3ArtifactStore
from scigraphrag.pipeline.graph.research_bundle import (
    research_bundle_key,
    restore_research_artifact,
)


def run_research_qa(
    request: QaRequest,
    artifacts: S3ArtifactStore,
    *,
    ollama_url: str,
    encoder: Any = None,
    transport: Any = None,
) -> JsonObject:
    """Q0-Q9 use the original code; this adapter only supplies scope and API fields."""
    bundle = artifacts.get_json_if_exists_verified(
        research_bundle_key(request.projectId, request.buildId)
    )
    if bundle is None:
        raise ValueError("SciGraph K8 artifact is unavailable for the requested Project/build")
    with TemporaryDirectory(prefix="scigraph-online-") as temporary:
        directory = Path(temporary) / "artifact"
        restore_research_artifact(bundle, directory, request.projectId, request.buildId)
        from scigraph.io.artifact import load_artifact

        artifact = load_artifact(directory)
        recorded = artifact.run_config
        build_config = recorded.get("config", {})
        embedding = build_config.get("embedding", {})
        llm = build_config.get("llm", {})
        if not isinstance(embedding, dict) or not isinstance(llm, dict):
            raise ValueError("SciGraph K8 model configuration is invalid")
        config = OnlineConfig.model_validate(
            {
                "run": {
                    "run_id": str(request.resultId),
                    "output_dir": str(Path(temporary) / "online"),
                },
                "kg": {"artifact_dirs": [str(directory)], "vector_backend": "memory"},
                "llm": {"provider": "ollama", "base_url": ollama_url, "model": llm["model"]},
                "embedding": {
                    "model": embedding["model"],
                    "revision": embedding["revision"],
                    "normalize": True,
                },
            }
        )
        prepare_run(config)  # Q0: model compatibility and prompt hashes
        scope = load_scope(config)  # Q1: validate K8 and construct the original KG/vector stores
        query_encoder = encoder or BGEQueryEncoder(
            load_encoder(
                config.embedding.model,
                config.embedding.revision,
                device=config.embedding.device,
                batch_size=config.embedding.batch_size,
                normalize=config.embedding.normalize,
            )
        )
        client = OllamaClient(config.llm, cache_dir=None, transport=transport)
        output = OnlinePipeline(config, scope, client, query_encoder).run_question(
            str(request.resultId), request.question
        )
        return _product_result(request, artifact, output)


def _product_result(request: QaRequest, artifact: Any, output: QuestionOutput) -> JsonObject:
    result = output.result
    claim_by_id = {claim.claim_id: claim for claim in artifact.claims}
    evidence_by_id = {item.evidence_id: item for item in artifact.evidence}
    source_by_id = {item.source_id: item for item in artifact.sources}
    citations: list[JsonObject] = []
    paths: list[JsonObject] = []
    seen: set[tuple[str, str]] = set()
    for path in result.top_paths:
        claim_ids = path.get("claim_ids", [])
        if not isinstance(claim_ids, list):
            continue
        public_claims: list[str] = []
        for research_id in claim_ids:
            claim = claim_by_id.get(research_id)
            if claim is None:
                continue
            claim_id = str(
                uuid5(NAMESPACE_URL, f"{request.buildId}:scigraph-full:claim:{research_id}")
            )
            public_claims.append(claim_id)
            for evidence_id in claim.evidence_ids:
                evidence = evidence_by_id.get(evidence_id)
                if evidence is None:
                    continue
                source = source_by_id.get(evidence.source_id)
                if source is None or not source.record_ids:
                    continue
                key = (claim_id, evidence_id)
                if key in seen:
                    continue
                seen.add(key)
                citations.append(
                    {
                        "claimId": claim_id,
                        "evidenceUnitId": str(
                            uuid5(
                                NAMESPACE_URL,
                                f"{request.buildId}:scigraph-full:evidence:{evidence_id}",
                            )
                        ),
                        "paperId": source.record_ids[0],
                        "sourceLocation": {
                            "startOffset": evidence.start,
                            "endOffset": evidence.end,
                        },
                    }
                )
        paths.append(
            {
                "pathId": path.get("path_id"),
                "claimIds": public_claims,
                "score": path.get("final"),
                "partial": path.get("partial", False),
            }
        )
    answer = result.qwen_answer
    answered = answer.strip().casefold() != "unknown" and bool(citations)
    return {
        "resultId": str(request.resultId),
        "buildId": str(request.buildId),
        "outcome": "ANSWERED" if answered else "INSUFFICIENT_EVIDENCE",
        "answer": answer if answered else "Không đủ bằng chứng có thể trích dẫn để trả lời.",
        "citations": citations[: request.maxEvidenceItems] if answered else [],
        "evidencePaths": paths if answered else [],
        "retrievalSummary": {
            "pipeline": "scigraph-v3-full",
            "variant": result.variant,
            "planType": result.plan_type,
            "failureCode": result.failure_code,
            "contextKind": result.context_kind,
            "candidatePathCount": len(result.top_paths),
            "q8bUsed": result.q8b_used,
            "kgScopeId": result.kg_scope_id,
            "llmCalls": output.cost.llm_calls,
        },
    }
