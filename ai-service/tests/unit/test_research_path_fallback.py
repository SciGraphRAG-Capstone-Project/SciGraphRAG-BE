from types import SimpleNamespace
from typing import Any, cast
from uuid import NAMESPACE_URL, uuid4, uuid5

from scigraph.llm.ollama_client import OllamaClient
from scigraph.online.answer import postprocess, postprocess_long, product_answer_prompt
from scigraphrag.application.dto.graph_api import QaRequest
from scigraphrag.application.use_cases.research_qa import (
    _artifact_path_fallback,
    _explain_verified_path,
    _product_result,
    _verified_hops,
)


def test_exact_entity_path_has_one_source_per_hop() -> None:
    request = QaRequest(
        correlationId=uuid4(),
        projectId=uuid4(),
        requestedByUserId=uuid4(),
        requestedByMemberId=uuid4(),
        buildId=uuid4(),
        resultId=uuid4(),
        idempotencyKey="path-test-1",
        question="How does Self-RAG connect to CRAG?",
    )
    entities = [
        SimpleNamespace(entity_id="a", canonical_name="Self-RAG", aliases=[]),
        SimpleNamespace(entity_id="b", canonical_name="Bridge", aliases=[]),
        SimpleNamespace(entity_id="c", canonical_name="CRAG", aliases=[]),
    ]
    claims = [
        SimpleNamespace(
            claim_id="c1",
            subject_entity_id="a",
            object_entity_id="b",
            predicate="uses",
            evidence_ids=["e1"],
        ),
        SimpleNamespace(
            claim_id="c2",
            subject_entity_id="b",
            object_entity_id="c",
            predicate="links to",
            evidence_ids=["e2"],
        ),
    ]
    evidence = [
        SimpleNamespace(evidence_id="e1", source_id="s1", start=1, end=10),
        SimpleNamespace(evidence_id="e2", source_id="s1", start=20, end=30),
    ]
    artifact = SimpleNamespace(
        entities=entities,
        claims=claims,
        evidence=evidence,
        sources=[SimpleNamespace(source_id="s1", record_ids=[str(uuid4())])],
    )

    result = _artifact_path_fallback(request, artifact)

    assert result is not None
    links, citations = result
    assert links == ["Self-RAG — uses — Bridge", "Bridge — links to — CRAG"]
    assert len(citations) == 2
    assert all(citation["paperId"] == artifact.sources[0].record_ids[0] for citation in citations)

    output = SimpleNamespace(
        result=SimpleNamespace(
            qwen_answer="unknown",
            top_paths=[],
            variant="sg_triple",
            plan_type="LINEAR",
            failure_code="NO_FIRST_HOP",
            context_kind="seed",
            q8b_used=True,
            kg_scope_id="scope",
        ),
        cost=SimpleNamespace(llm_calls=3),
    )
    answer = _product_result(request, artifact, output)
    assert answer["outcome"] == "INSUFFICIENT_EVIDENCE"
    assert answer["citations"] == []


def test_verified_hops_show_evidence_in_path_order() -> None:
    contexts = (
        {
            "claimId": "claim-1",
            "status": "ACCEPTED",
            "valid": True,
            "active": True,
            "subjectEntityId": "self-rag",
            "subjectName": "Self-RAG",
            "objectEntityId": "crag",
            "objectName": "CRAG",
            "predicate": "critic model of",
            "evidence": [{"id": "evidence-1", "text": "First quote"}],
        },
        {
            "claimId": "claim-2",
            "status": "ACCEPTED",
            "valid": True,
            "active": True,
            "subjectEntityId": "corrective",
            "subjectName": "Corrective RAG",
            "objectEntityId": "crag",
            "objectName": "CRAG",
            "predicate": "requires",
            "evidence": [{"id": "evidence-2", "text": "Second quote"}],
        },
    )

    hops = _verified_hops(["claim-1", "claim-2"], contexts)

    assert [(hop["fromEntity"], hop["toEntity"]) for hop in hops] == [
        ("Self-RAG", "CRAG"),
        ("CRAG", "Corrective RAG"),
    ]
    assert [hop["evidence"][0]["text"] for hop in hops] == ["First quote", "Second quote"]
    assert hops[1]["relation"] == "reverse of: requires"
    assert (
        _verified_hops(
            ["claim-1", "claim-2"], (contexts[0], {**contexts[1], "status": "NEEDS_REVIEW"})
        )
        == []
    )


def test_requested_waypoints_override_shortcut_and_ignore_chat_history() -> None:
    request = QaRequest(
        correlationId=uuid4(),
        projectId=uuid4(),
        requestedByUserId=uuid4(),
        requestedByMemberId=uuid4(),
        buildId=uuid4(),
        resultId=uuid4(),
        idempotencyKey="path-test-waypoints",
        question=(
            "USER: CRAG liên hệ với Advanced RAG?\n"
            "CURRENT USER QUESTION: ASQA liên hệ với Advanced RAG "
            "qua Self-RAG và CRAG như thế nào?"
        ),
    )
    names = ["ASQA", "Self-RAG", "CRAG", "Advanced RAG"]
    entities = [
        SimpleNamespace(entity_id=str(i), canonical_name=name, aliases=[])
        for i, name in enumerate(names)
    ]
    pairs = [(0, 3), (0, 1), (1, 2), (2, 3)]
    claims = [
        SimpleNamespace(
            claim_id=f"c{i}",
            subject_entity_id=str(start),
            object_entity_id=str(end),
            predicate="links to",
            evidence_ids=[f"e{i}"],
        )
        for i, (start, end) in enumerate(pairs)
    ]
    artifact = SimpleNamespace(
        entities=entities,
        claims=claims,
        evidence=[
            SimpleNamespace(evidence_id=f"e{i}", source_id="s1", start=i, end=i + 1)
            for i in range(4)
        ],
        sources=[SimpleNamespace(source_id="s1", record_ids=[str(uuid4())])],
    )

    recovered = _artifact_path_fallback(request, artifact)
    assert recovered is not None
    links, citations = recovered
    assert links == [
        "ASQA — links to — Self-RAG",
        "Self-RAG — links to — CRAG",
        "CRAG — links to — Advanced RAG",
    ]
    assert len(citations) == 3

    one_hop = _artifact_path_fallback(
        request.model_copy(update={"question": "How does Self-RAG connect to CRAG?"}), artifact
    )
    two_hops = _artifact_path_fallback(
        request.model_copy(update={"question": "How does ASQA connect to CRAG via Self-RAG?"}),
        artifact,
    )
    assert one_hop is not None and len(one_hop[0]) == 1
    assert two_hops is not None and len(two_hops[0]) == 2

    output = SimpleNamespace(
        result=SimpleNamespace(
            qwen_answer="A model answer that would otherwise use the shortcut.",
            top_paths=[],
            variant="sg_triple",
            plan_type="LINEAR",
            failure_code=None,
            context_kind="seed",
            q8b_used=True,
            kg_scope_id="scope",
        ),
        cost=SimpleNamespace(llm_calls=3),
    )
    answer = _product_result(request, artifact, output)
    assert answer["outcome"] == "INSUFFICIENT_EVIDENCE"
    assert answer["citations"] == []


def test_explanation_uses_verified_hops_and_source_excerpts() -> None:
    request = QaRequest(
        correlationId=uuid4(),
        projectId=uuid4(),
        requestedByUserId=uuid4(),
        requestedByMemberId=uuid4(),
        buildId=uuid4(),
        resultId=uuid4(),
        idempotencyKey="path-explanation-test",
        question="How does ASQA connect to CRAG via Self-RAG?",
    )
    hops = [
        {
            "fromEntity": "ASQA",
            "relation": "outperforms",
            "toEntity": "Self-RAG",
            "evidence": [{"text": "ASQA outperforms Self-RAG on the benchmark."}],
        },
        {
            "fromEntity": "Self-RAG",
            "relation": "critic model of",
            "toEntity": "CRAG",
            "evidence": [{"text": "CRAG uses a Self-RAG critic model."}],
        },
    ]
    captured: dict[str, Any] = {}

    def call_text(**kwargs: Any) -> SimpleNamespace:
        captured.update(kwargs)
        return SimpleNamespace(
            ok=True,
            parsed={
                "text": "ASQA is compared with Self-RAG; "
                "Self-RAG is linked to CRAG through a critic model."
            },
        )

    answer, generated = _explain_verified_path(
        request, hops, cast(OllamaClient, SimpleNamespace(call_text=call_text))
    )

    assert generated
    assert answer.startswith("ASQA is compared")
    assert "ASQA outperforms Self-RAG on the benchmark." in captured["user"]
    assert "CRAG uses a Self-RAG critic model." in captured["user"]
    assert captured["user"].index("ASQA outperforms") < captured["user"].index("CRAG uses")

    def unrelated_answer(**_kwargs: Any) -> SimpleNamespace:
        return SimpleNamespace(
            ok=True,
            parsed={"text": "ASQA connects through TriviaQA to CRAG."},
        )

    fallback, accepted = _explain_verified_path(
        request, hops, cast(OllamaClient, SimpleNamespace(call_text=unrelated_answer))
    )
    assert not accepted
    assert "Self-RAG" in fallback


def test_short_acronyms_anchor_recovered_path_instead_of_unrelated_first_path() -> None:
    request = QaRequest(
        correlationId=uuid4(),
        projectId=uuid4(),
        requestedByUserId=uuid4(),
        requestedByMemberId=uuid4(),
        buildId=uuid4(),
        resultId=uuid4(),
        idempotencyKey="grape-mdr-path-test",
        question=(
            "GRAPE dùng phương pháp nào để lấy đoạn liên quan, "
            "và MDR mở rộng phương pháp đó ra sao?"
        ),
    )
    names = {"grape": "GRAPE", "dpr": "DPR", "mdr": "MDR", "trivia": "TriviaQA"}
    entities = [
        SimpleNamespace(entity_id=entity_id, canonical_name=name, aliases=[])
        for entity_id, name in names.items()
    ]
    edges = [
        ("grape", "trivia"),
        ("trivia", "dpr"),
        ("grape", "dpr"),
        ("dpr", "mdr"),
    ]
    claims = [
        SimpleNamespace(
            claim_id=f"c{index}",
            subject_entity_id=start,
            object_entity_id=end,
            predicate="uses" if index == 2 else "extends",
            evidence_ids=[f"e{index}"],
        )
        for index, (start, end) in enumerate(edges)
    ]
    artifact = SimpleNamespace(
        entities=entities,
        claims=claims,
        evidence=[
            SimpleNamespace(evidence_id=f"e{index}", source_id="s1", start=index, end=index + 1)
            for index in range(len(edges))
        ],
        sources=[SimpleNamespace(source_id="s1", record_ids=[str(uuid4())])],
    )
    recovered = _artifact_path_fallback(request, artifact)
    assert recovered is not None
    assert len(recovered[0]) == 2
    assert "DPR" in recovered[0][0]
    assert "MDR" in recovered[0][1]

    def contexts(_project_id, _build_id, claim_ids):
        expected = [
            str(uuid5(NAMESPACE_URL, f"{request.buildId}:scigraph-full:claim:c0")),
            str(uuid5(NAMESPACE_URL, f"{request.buildId}:scigraph-full:claim:c1")),
            str(uuid5(NAMESPACE_URL, f"{request.buildId}:scigraph-full:claim:c2")),
            str(uuid5(NAMESPACE_URL, f"{request.buildId}:scigraph-full:claim:c3")),
        ]
        assert claim_ids == expected
        return tuple(
            {
                "claimId": claim_id,
                "status": "ACCEPTED",
                "valid": True,
                "active": True,
                "subjectEntityId": start,
                "subjectName": names[start],
                "objectEntityId": end,
                "objectName": names[end],
                "predicate": claims[index].predicate,
                "evidence": [
                    {
                        "id": f"evidence-{index}",
                        "paperId": artifact.sources[0].record_ids[0],
                        "text": f"Source excerpt {index}",
                        "sourceLocation": {"startOffset": index},
                    }
                ],
            }
            for claim_id, index, (start, end) in zip(claim_ids, range(4), edges, strict=True)
        )

    output = SimpleNamespace(
        result=SimpleNamespace(
            qwen_answer="GRAPE is related to TriviaQA and TriviaQA is related to DPR.",
            top_paths=[{"claim_ids": ["c0", "c1"]}, {"claim_ids": ["c2", "c3"]}],
            variant="sg_triple",
            plan_type="LINEAR",
            failure_code=None,
            context_kind="seed",
            q8b_used=True,
            kg_scope_id="scope",
        ),
        cost=SimpleNamespace(llm_calls=2),
    )
    answer = _product_result(
        request,
        artifact,
        output,
        cast(Any, SimpleNamespace(qa_path_contexts=contexts)),
    )
    assert answer["outcome"] == "ANSWERED"
    assert answer["answer"] == output.result.qwen_answer
    assert answer["evidencePaths"] == []
    first_hops = answer["retrievedPaths"][0]["hops"]
    assert [(hop["fromEntity"], hop["toEntity"]) for hop in first_hops] == [
        ("GRAPE", "TriviaQA"),
        ("TriviaQA", "DPR"),
    ]
    second_hops = answer["retrievedPaths"][1]["hops"]
    assert [(hop["fromEntity"], hop["toEntity"]) for hop in second_hops] == [
        ("GRAPE", "DPR"),
        ("DPR", "MDR"),
    ]
    assert [citation["claimId"] for citation in answer["citations"]] == [
        str(uuid5(NAMESPACE_URL, f"{request.buildId}:scigraph-full:claim:c0")),
        str(uuid5(NAMESPACE_URL, f"{request.buildId}:scigraph-full:claim:c1")),
        str(uuid5(NAMESPACE_URL, f"{request.buildId}:scigraph-full:claim:c2")),
        str(uuid5(NAMESPACE_URL, f"{request.buildId}:scigraph-full:claim:c3")),
    ]


def test_product_answer_keeps_multiline_q8_text_without_changing_research_parser() -> None:
    raw = "Answer: First supported point.\nSecond supported point."
    assert postprocess(raw) == "First supported point"
    assert postprocess_long(raw) == "First supported point.\nSecond supported point."
    prompt = (
        "Reply with the shortest possible answer (an entity name, date, or number). "
        "For yes/no questions reply exactly: yes or no. If the source passages and "
        "knowledge paths are not sufficient, reply exactly: unknown"
    )
    assert product_answer_prompt(prompt, False) == prompt
    assert "explain the answer in 2-5 clear sentences" in product_answer_prompt(prompt, True)


def test_q8b_related_claim_can_cite_an_answer_without_a_ranked_path() -> None:
    request = QaRequest(
        correlationId=uuid4(),
        projectId=uuid4(),
        requestedByUserId=uuid4(),
        requestedByMemberId=uuid4(),
        buildId=uuid4(),
        resultId=uuid4(),
        idempotencyKey="q8b-related-claim",
        question="What does DPR use?",
    )
    paper_id = str(uuid4())
    artifact = SimpleNamespace(
        entities=[],
        claims=[SimpleNamespace(claim_id="c1", evidence_ids=["e1"])],
        evidence=[SimpleNamespace(evidence_id="e1", source_id="s1", start=1, end=9)],
        sources=[SimpleNamespace(source_id="s1", record_ids=[paper_id])],
    )
    output = SimpleNamespace(
        result=SimpleNamespace(
            qwen_answer="DPR uses two BERT encoders to retrieve passages.",
            top_paths=[],
            variant="sg_triple",
            plan_type="LINEAR",
            failure_code=None,
            context_kind="seed",
            q8b_used=True,
            kg_scope_id="scope",
        ),
        trace={"q8b": {"claims_selected": [{"claim_id": "c1"}]}},
        cost=SimpleNamespace(llm_calls=3),
    )
    answer = _product_result(request, artifact, output)
    assert answer["outcome"] == "ANSWERED"
    assert answer["answer"] == output.result.qwen_answer
    assert answer["citations"][0]["paperId"] == paper_id
    assert answer["evidencePaths"] == []
