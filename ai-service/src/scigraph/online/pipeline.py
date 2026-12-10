"""Run the Online flow Q0-Q9 (spec 06, "Điều phối").

sg_node and sg_triple run the same Q2-Q3 and Q5-Q9; only the Q4 seed function of root steps
differs (``Linker.link_root`` versus ``linking_triple.link_triple``).
"""

from __future__ import annotations

import json
import sys
import time
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from scigraph.llm.ollama_client import OllamaClient, Transport
from scigraph.online.ann import TripleANN
from scigraph.online.answer import Answerer
from scigraph.online.config import (
    OnlineConfig,
    OnlineStop,
    config_hash,
    prepare_run,
    resolve_output_dir,
)
from scigraph.online.linking import Linker
from scigraph.online.linking_triple import triple_seed_function
from scigraph.online.llm_calls import CallInfo
from scigraph.online.models import CostRecord, IntersectionResult, QuestionResult, ScoredPath
from scigraph.online.plan_check import plan_and_check, q3_record
from scigraph.online.planner import Planner
from scigraph.online.q8b import Q8bRunner, no_path_branches, should_run
from scigraph.online.render import (
    Renderer,
    context_kind,
    entity_chunks,
    has_partial_branch,
    printed_path_info,
    seed_chunks,
    select_passages,
    select_top_k,
)
from scigraph.online.scope import Scope, load_scope
from scigraph.online.scoring import (
    chunk_cosine,
    close_multi_seed,
    compute,
    score_branches,
    scoring_trace,
)
from scigraph.online.synonym import SynonymFilter
from scigraph.online.trace import RunWriter
from scigraph.online.traverse import Traverser
from scigraph.online.vectors import BGEQueryEncoder, Neo4jGateway

STAGES = ("q2", "q3", "q4", "q5", "q6", "q7", "q8")


@dataclass
class QuestionOutput:
    result: QuestionResult
    cost: CostRecord
    trace: dict[str, Any]
    logs: list[dict[str, Any]]
    flags: dict[str, Any]  # summary counters: context_overflow, n_seeds, fallback, ...


class OnlinePipeline:
    def __init__(self, config: OnlineConfig, scope: Scope, client: OllamaClient, encoder: Any):
        self.config = config
        self.variant = config.run.variant
        self.scope = scope
        self.kg = scope.kg
        self.vectors = scope.vectors
        self.encoder = encoder
        self.config_hash = config_hash(config)
        self.planner = Planner(config, client)
        self.ann = TripleANN(config, self.kg, self.vectors, encoder)
        # spec 09 F3: one synonym filter for Q4.3 and Q6.4, reset per question
        self.synonyms = SynonymFilter(config.traverse.synonym_min_weight)
        self.linker = Linker(
            config, self.kg, self.vectors, encoder, triple_ann=self.ann, synonyms=self.synonyms
        )
        self.seed_fn = (
            self.linker.link_root
            if self.variant == "sg_node"
            else triple_seed_function(self.linker)
        )
        self.traverser = Traverser(config, self.kg, self.vectors, self.ann, synonyms=self.synonyms)
        self.renderer = Renderer(self.kg, config.answer.evidence_max_chars)
        self.answerer = Answerer(config, client, self.renderer, self.kg)
        self.q8b = (  # spec 10 (M31): only built when enabled
            Q8bRunner(config, client, self.renderer, self.kg, self.vectors, self.ann)
            if config.answer.q8b.enabled
            else None
        )

    def run_question(self, question_id: str, question: str) -> QuestionOutput:  # noqa: C901
        started = time.perf_counter()
        seconds = dict.fromkeys(STAGES, 0.0)
        calls: list[CallInfo] = []
        trace: dict[str, Any] = {}
        codes: list[str] = []
        flags: dict[str, Any] = {}
        plan = None
        computed = None
        graph_answer = None
        ranked: dict[str | None, list[ScoredPath]] = {}
        seeds: list[tuple[str, str]] = []  # spec 06b C: (seed, chunk) of branches without a path
        expected = None
        link_seeds: dict[str | None, list[str]] = {}  # Q8b: Q4 seeds per branch
        link_failed = False
        chain_codes: dict[str | None, str | None] = {}  # Q8b: Q6 failure code per branch
        self.ann.reset()
        self.linker.reset()
        self.synonyms.reset()
        clock = time.perf_counter()
        outcome = plan_and_check(self.planner, self.config, question_id, question)  # Q2, Q3
        calls += outcome.calls
        seconds["q2"] = outcome.calls[0].seconds
        seconds["q3"] = time.perf_counter() - clock - seconds["q2"]
        trace.update(outcome.trace())
        flags["q3"] = q3_record(trace["plan_audit"])
        if outcome.audit.failure_code:
            codes.append(outcome.audit.failure_code)
        else:
            plan = outcome.plan
            assert plan is not None
            clock = time.perf_counter()
            ann_before = self.ann.seconds
            links = self.linker.link_all(plan, self.seed_fn)  # Q4
            q4_ann = self.ann.seconds - ann_before  # sg_triple: root-step Triple ANN (Q5 work)
            seconds["q4"] = time.perf_counter() - clock - q4_ann
            trace["seed_linking"] = links.trace
            roots = [link for link in links.links if link.role == "root"]
            flags["n_seeds"] = max((len(link.selected_all) for link in roots), default=0)
            flags["fallback"] = any(link.fallback for link in roots)
            if self.variant == "sg_triple":  # spec 09: exact | soft | fallback per root step
                flags["seed_branch"] = [row["seed_branch"] for row in self.linker.triple_trace]
            expected = links.expected
            link_seeds, link_failed = links.seeds, links.failure_code is not None
            if links.failure_code:
                codes.append(links.failure_code)
            else:
                ann_before = self.ann.seconds
                q_question = self.ann.question_vector(question)  # Q5.0, after Q3-Q4 passed
                q5_question = self.ann.seconds - ann_before
                chunk_cos = chunk_cosine(self.vectors, q_question)
                clock = time.perf_counter()
                ann_before = self.ann.seconds
                traversal = self.traverser.traverse_plan(plan, links.starts, chunk_cos)  # Q5+Q6
                q6_ann = self.ann.seconds - ann_before
                seconds["q5"] = q4_ann + q5_question + q6_ann
                seconds["q6"] = time.perf_counter() - clock - q6_ann
                trace["ann"] = self.ann.trace_dict()
                trace["traversal"] = {
                    **traversal.trace(),
                    "synonym_skipped": self.synonyms.counts(),  # Q4.3 + Q6.4 (spec 09 F3)
                }
                codes += traversal.codes
                chain_codes = {b: c.failure_code for b, c in traversal.chains.items()}
                clock = time.perf_counter()
                ranked = score_branches(traversal.paths, self.config, chunk_cos)  # Q7.1
                scoring: dict[str, Any] = {"paths": scoring_trace(ranked)}
                if not traversal.codes:
                    result = compute(self.kg, plan, ranked, links.expected, self.config)
                    computed, graph_answer = result.computed, result.graph_answer
                    codes += result.codes
                    scoring.update(result.trace)
                elif plan.plan_type == "CONVERGING" and not has_partial_branch(ranked):
                    # spec 06b 3.2: with a partial branch computed stays None ("not available")
                    computed = IntersectionResult(nodes=[], status="NO_INTERSECTION")
                if self.variant == "sg_triple":
                    flags["close_multi_seed"] = close_multi_seed(self.kg, ranked)
                    scoring["close_multi_seed"] = flags["close_multi_seed"]
                trace["scoring"] = scoring
                seconds["q7"] = time.perf_counter() - clock
                branches = list(plan.chains())
                seeds = seed_chunks(  # spec 06b 4.1-4.2
                    self.kg,
                    branches,
                    links.seeds,
                    ranked,
                    self.config.answer.seed_passages_per_seed,
                )
        clock = time.perf_counter()
        a = self.config.answer
        top, required = select_top_k(plan, ranked, computed, a.top_k_paths)  # Q8.1
        entities = entity_chunks(self.kg, required, a.entity_pages_per_node)  # spec 09 F7
        passages = select_passages(  # Q8.2 (spec 06b 2.2; order of spec 09 F7)
            self.kg,
            top,
            required,
            a.max_chunks,
            a.chunk_char_budget,
            a.passage_max_chars,
            seeds,
            entities,
        )
        kind = context_kind(list(plan.chains()) if plan is not None else [], ranked, passages)
        lines = self.renderer.computation_lines(plan, ranked, computed, expected)  # Q8.5
        answer = self.answerer.generate_answer(question_id, question, top, passages, lines, plan)
        calls.append(answer.call)
        if answer.failure_code:
            codes.append(answer.failure_code)
        flags["context_overflow"] = answer.context_overflow
        seconds["q8"] = time.perf_counter() - clock
        trace["answer"] = {
            **answer.trace(graph_answer),
            "context_kind": kind,
            "computed_text": lines,
            "required_path_ids": [s.path_id for s in required],
            "printed_paths": printed_path_info(self.kg, top),
        }
        final_answer = answer.answer
        q8b_fields: dict[str, Any] = {}
        extra_chars = 0
        if self.q8b is not None:
            seconds["q8b"] = 0.0
            flags["q8b_used"] = False
        if self.q8b is not None and should_run(self.config, answer):  # spec 10 Q8b.0
            clock = time.perf_counter()
            failed = no_path_branches(plan, link_seeds, link_failed, chain_codes)
            q8b = self.q8b.run(
                question_id, question, plan, top, passages, answer, link_seeds, failed
            )
            calls.append(q8b.call)
            seconds["q8b"] = time.perf_counter() - clock
            trace["q8b"] = q8b.trace
            final_answer = q8b.answer
            extra_chars = q8b.extra_chars
            q8b_fields = {
                "q8b_used": True,
                "q8_answer_first": answer.answer,
                "q8b_answer": q8b.answer,
                "q8b_error": q8b.error,
            }
            flags["q8b_used"] = True
            flags["q8b_context_overflow"] = q8b.context_overflow
            flags["q8b_passages_added"] = len(q8b.trace["passages_added"])
        warnings = []
        if answer.context_overflow:
            warnings.append("CONTEXT_OVERFLOW")
        if trace.get("q8b", {}).get("context_overflow"):
            warnings.append("Q8B_CONTEXT_OVERFLOW")
        if warnings:
            trace["warnings"] = warnings
        if codes:
            trace["failure_codes"] = codes
        seconds = {k: round(v, 4) for k, v in seconds.items()}
        seconds["total"] = round(time.perf_counter() - started, 4)
        result = QuestionResult(
            question_id=question_id,
            kg_scope_id=self.scope.kg_scope_id,
            config_hash=self.config_hash,
            variant=self.variant,
            plan_type=plan.plan_type if plan is not None else None,
            failure_code=codes[0] if codes else None,
            qwen_answer=final_answer,
            graph_answer=graph_answer,
            top_paths=[s.summary() for s in top],
            chunk_ids=passages.chunk_ids,
            computed=computed.model_dump(mode="json") if computed is not None else None,
            passages=passages.selected,
            context_kind=kind,  # type: ignore[arg-type]
            **q8b_fields,
        )
        cost = CostRecord(
            question_id=question_id,
            llm_calls=len(calls),
            prompt_tokens=sum(c.prompt_tokens for c in calls),
            output_tokens=sum(c.output_tokens for c in calls),
            chunk_chars=passages.chars_total + extra_chars,  # passage chars (06b), + Q8b (10)
            seconds=seconds,
        )
        flags["context_kind"] = kind
        flags["synonym_skipped"] = self.synonyms.counts()
        flags["n_passages"] = len(passages.selected)
        flags["passages_skipped"] = [row["reason"] for row in passages.skipped]
        logs = [row for c in calls for row in c.logs]
        return QuestionOutput(result, cost, trace, logs, flags)


# --- run ------------------------------------------------------------------------------------------
def load_questions(config: OnlineConfig) -> list[tuple[str, str]]:
    path = Path(config.data.questions)
    if not path.is_file():
        raise OnlineStop("QUESTIONS_MISSING", f"{path} not found")
    rows = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.strip():
            row = json.loads(line)
            rows.append((str(row.get("question_id") or row.get("record_id")), str(row["question"])))
    if config.data.split_file:
        if config.data.split is None:
            raise OnlineStop("SPLIT_MISSING", "data.split_file is set: choose --split dev|test")
        split = json.loads(Path(config.data.split_file).read_text(encoding="utf-8"))
        wanted = set(split[config.data.split])
        rows = [r for r in rows if r[0] in wanted]
    rows = rows[config.data.start_index :]
    if config.data.limit is not None:
        rows = rows[: config.data.limit]
    return rows


def _stderr(message: str) -> None:
    print(message, file=sys.stderr, flush=True)


def run_online(
    config: OnlineConfig,
    *,
    force: bool = False,
    transport: Transport | None = None,
    encoder: Any = None,
    gateway: Neo4jGateway | None = None,
    scope: Scope | None = None,
    log: Callable[[str], None] = _stderr,
) -> dict[str, Any]:
    payload = prepare_run(config)  # Q0
    output_dir = resolve_output_dir(config)
    writer = RunWriter(output_dir, payload["config_hash"], force=force)
    done = writer.prepare()
    writer.write_json("run_config.json", payload)
    scope = scope or load_scope(config, gateway=gateway)  # Q1
    writer.write_json("scope_report.json", scope.report)
    log(f"[Q1] {scope.kg_scope_id}: {scope.report['counts']} ({scope.report['backend']})")
    questions = load_questions(config)
    client = OllamaClient(config.llm, cache_dir=Path(config.llm.cache_dir), transport=transport)
    if encoder is None:
        from scigraph.embed.encoder import load_encoder

        e = config.embedding
        encoder = BGEQueryEncoder(
            load_encoder(
                e.model, e.revision, device=e.device, batch_size=e.batch_size, normalize=e.normalize
            )
        )
    pipeline = OnlinePipeline(config, scope, client, encoder)
    todo = [(qid, text) for qid, text in questions if qid not in done]
    log(
        f"[Q2-Q9] {config.run.variant}: {len(todo)} questions to run "
        f"({len(done)} already in results.jsonl)"
    )
    every = config.run.checkpoint_every
    for index, (qid, text) in enumerate(todo, 1):
        out = pipeline.run_question(qid, text)
        sync = index % every == 0 or index == len(todo)
        writer.write_trace(qid, out.trace)
        writer.append("llm_outputs.jsonl", out.logs, sync=sync)
        writer.append("flags.jsonl", [{"question_id": qid, **out.flags}], sync=sync)
        writer.append("cost.jsonl", [out.cost.model_dump(mode="json")], sync=sync)
        writer.append("results.jsonl", [out.result.model_dump(mode="json")], sync=sync)
        if index % 10 == 0 or index == len(todo):
            log(f"[Q9] {index}/{len(todo)} {qid} -> {out.result.qwen_answer!r}")
    summary = {"run_id": payload["run_id"], "variant": config.run.variant, **writer.summary()}
    writer.write_json("summary.json", summary)
    return {"output_dir": str(output_dir), **summary}
