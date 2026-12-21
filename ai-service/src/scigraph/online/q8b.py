"""Q8b: ask Qwen once more when Q8 answered "unknown" (spec 10, M31; docs/DECISIONS.md D-M31-1,
D-M31-2). Off by default (``answer.q8b.enabled``); Q0-Q8 are not changed by this module.

Q8b.1 queries: the missing step of the best partial paths printed at Q8, the first step of a branch
with NO_SEED_ENTITY / NO_FIRST_HOP, then the original question (its Q5.0 vector is reused).
Q8b.2 candidate entities: top-k by the ``entity_profile`` vector per query, every Q4 seed and the
end entity of every printed partial path. Q8b.3 claims: claims linked to a candidate entity plus the
Triple ANN (``triple_context``) hits of every query, minus the claims of the printed paths, ranked
by the best ``triple_context`` cosine with a query. Q8b.4 passages: the passage (spec 06b rule A)
of each chosen claim not already in the Q8 context, within the Q8b budget. Q8b.5 prompt
``q8_answer_v6`` (closed questions, v5 + related facts) or ``q8_answer_v6_open`` (open questions,
v4 + related facts). No vector search over ``chunk_text`` happens here.
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass, field
from typing import Any

from scigraph.llm.ollama_client import OllamaClient
from scigraph.online.ann import TripleANN, search_text
from scigraph.online.answer import (
    AnswerOutcome, answer_options, postprocess, postprocess_long, product_answer_prompt,
)
from scigraph.online.config import OnlineConfig, read_prompt
from scigraph.online.kg_memory import KGMemory
from scigraph.online.llm_calls import CallInfo, call_text, fill
from scigraph.online.models import PassageSelection, Plan, ScoredPath
from scigraph.online.render import (
    SAME_AS_ABOVE,
    Renderer,
    _order,
    passage_of,
    render_passages,
    shorten,
)

STAGE = "q8b_answer"
NO_RELATED_FACTS = "(no related facts)"
NO_PATH_CODES = ("NO_SEED_ENTITY", "NO_FIRST_HOP")  # spec 10 Q8b.1 item 2
PARTIAL_QUERIES = 2  # spec 10 Q8b.1 item 1: at most 2 (distinct) missing-step queries


def should_run(config: OnlineConfig, answer: AnswerOutcome) -> bool:
    """Q8b.0: enabled, the post-processed Q8 answer is "unknown" and Q8 itself had no LLM error."""
    return (
        config.answer.q8b.enabled
        and answer.answer == "unknown"
        and answer.failure_code != "LLM_ERROR"
    )


def _key(text: str) -> str:
    return text.strip().lower()


def no_path_branches(
    plan: Plan | None,
    seeds: dict[str | None, list[str]],
    link_failed: bool,
    chain_codes: dict[str | None, str | None],
) -> list[str | None]:
    """Branches (plan order) with NO_SEED_ENTITY (Q4 found no seed for the branch) or NO_FIRST_HOP
    (Q6 found no first hop). ``chain_codes`` = Q6 failure code per walked branch."""
    if plan is None:
        return []
    out: list[str | None] = []
    for branch, chain in plan.chains().items():
        if not chain:
            continue
        if link_failed and branch not in seeds:
            out.append(branch)
            continue
        code = chain_codes.get(branch)
        if code is not None and code.split("@", 1)[0] in NO_PATH_CODES:
            out.append(branch)
    return out


def build_queries(
    kg: KGMemory,
    plan: Plan | None,
    top: Sequence[ScoredPath],
    failed_branches: Sequence[str | None],
    question: str,
    max_queries: int,
) -> list[dict[str, Any]]:
    """Q8b.1: [{text, source}] in order, deduplicated by ``strip().lower()``; the original question
    is always last, so at most ``max_queries - 1`` queries come from items 1 and 2.

    Item 1 (D-M31-2): printed partial paths by rank (best first); the missing step with the bound
    variables replaced, until 2 distinct texts. Item 2: the first step of every branch without any
    path (NO_SEED_ENTITY, NO_FIRST_HOP)."""
    found: list[dict[str, Any]] = []
    seen = {_key(question)}
    if plan is not None:
        chains = plan.chains()
        partial_texts = 0
        for s in _order([s for s in top if s.path.partial]):
            if partial_texts == PARTIAL_QUERIES:
                break
            chain = chains.get(s.path.branch) or []
            if s.path.completed_steps >= len(chain):
                continue
            text = search_text(kg, chain[s.path.completed_steps], s.path.binding_map)
            if _key(text) in seen:
                continue
            seen.add(_key(text))
            partial_texts += 1
            found.append({"text": text, "source": "partial", "path_id": s.path_id})
        for branch in failed_branches:
            chain = chains.get(branch) or []
            if not chain:
                continue
            text = search_text(kg, chain[0], {})
            if _key(text) in seen:
                continue
            seen.add(_key(text))
            found.append({"text": text, "source": "no_path", "branch": branch})
    found = found[: max(0, max_queries - 1)]
    found.append({"text": question, "source": "question"})
    return found


@dataclass
class Q8bOutcome:
    answer: str
    call: CallInfo
    error: str | None
    context_overflow: bool
    extra_chars: int
    trace: dict[str, Any] = field(default_factory=dict)


class Q8bRunner:
    def __init__(
        self,
        config: OnlineConfig,
        client: OllamaClient,
        renderer: Renderer,
        kg: KGMemory,
        vectors: Any,
        ann: TripleANN,
    ) -> None:
        self.config = config
        self.cfg = config.answer.q8b
        self.client = client
        self.renderer = renderer
        self.kg = kg
        self.vectors = vectors
        self.ann = ann
        self.encoder = ann.encoder
        version = self.cfg.prompt_version
        self.templates = {
            True: (
                version,
                read_prompt(f"{version}.system.txt"),
                read_prompt(f"{version}.user.txt"),
            ),
            False: (
                f"{version}_open",
                read_prompt(f"{version}_open.system.txt"),
                read_prompt(f"{version}_open.user.txt"),
            ),
        }

    # --- Q8b.1 -----------------------------------------------------------------------------------
    def query_vectors(self, queries: list[dict[str, Any]], question: str) -> list[Any]:
        """Items 1-2: embedded with the query instruction, reusing the Q5 cache of TripleANN when
        the text was already searched; the question: the Q5.0 vector ``q_question`` (embedded here
        only when Q5.0 did not run, i.e. PLAN_INVALID or a Q4 failure)."""
        instruction = self.config.embedding.query_instruction
        out = []
        for row in queries:
            if row["source"] == "question":
                q = self.ann.q_question
                if q is None:
                    q = self.encoder.encode(question, instruction=instruction)
            elif row["text"] in self.ann.cache:
                q = self.ann.cache[row["text"]][0]
            else:
                q = self.encoder.encode(row["text"], instruction=instruction)
            out.append(q)
        return out

    # --- Q8b.2 -----------------------------------------------------------------------------------
    def entity_candidates(
        self, vectors_q: list[Any], seeds: Sequence[str], bridges: Sequence[str]
    ) -> list[tuple[str, float]]:
        k = self.cfg.entity_top_k
        cands: list[str] = []
        for q in vectors_q:
            for entity_id, _ in self.vectors.ann("entity_profile", q, k):
                if entity_id in self.kg.entity and entity_id not in cands:
                    cands.append(entity_id)
        for entity_id in [*seeds, *bridges]:
            if entity_id in self.kg.entity and entity_id not in cands:
                cands.append(entity_id)
        scored = self._best_cos("entity_profile", vectors_q, cands)
        return sorted(scored.items(), key=lambda item: (-item[1], item[0]))

    def _best_cos(self, kind: str, vectors_q: list[Any], ids: list[str]) -> dict[str, float]:
        have = [i for i in ids if self.vectors.has(kind, i)]
        best = {i: float("-inf") for i in have}
        for q in vectors_q:
            for i, value in zip(have, self.vectors.cos(kind, q, have), strict=True):
                best[i] = max(best[i], float(value))
        return best

    # --- Q8b.3 -----------------------------------------------------------------------------------
    def select_claims(
        self, vectors_q: list[Any], entities: Sequence[str], printed_claims: set[str]
    ) -> list[dict[str, Any]]:
        sources: dict[str, list[str]] = {}
        for entity_id in entities:
            for table in (self.kg.out, self.kg.in_):
                for claim_id, _ in table.get(entity_id, ()):
                    sources.setdefault(claim_id, [])
                    if "adjacent" not in sources[claim_id]:
                        sources[claim_id].append("adjacent")
        for q in vectors_q:
            for claim_id, _ in self.vectors.ann("triple_context", q, self.cfg.claim_ann_k):
                if claim_id in self.kg.claim:
                    sources.setdefault(claim_id, [])
                    if "ann" not in sources[claim_id]:
                        sources[claim_id].append("ann")
        ids = sorted(c for c in sources if c not in printed_claims)
        scores = self._best_cos("triple_context", vectors_q, ids)
        ranked = sorted(scores.items(), key=lambda item: (-item[1], item[0]))
        return [
            {"claim_id": c, "score": s, "sources": sources[c]}
            for c, s in ranked[: self.cfg.claim_top_k]
        ]

    # --- Q8b.4 -----------------------------------------------------------------------------------
    def add_passages(
        self, passages: PassageSelection, claims: list[dict[str, Any]]
    ) -> tuple[PassageSelection, list[dict[str, Any]], list[dict[str, Any]], int]:
        """(Q8 + Q8b passages, added rows, skipped rows, extra characters). The Q8 passages stay in
        their order; a claim whose chunk is already in a passage reuses its label."""
        max_chars = self.config.answer.passage_max_chars
        label_of = dict(passages.label_of)
        selected = list(passages.selected)
        texts = list(passages.texts)
        added: list[dict[str, Any]] = []
        skipped: list[dict[str, Any]] = []
        tried: set[tuple[str, ...]] = set()
        extra = 0
        for row in claims:
            c = self.kg.claim_chunk(row["claim_id"])
            if c in label_of:
                continue
            p = passage_of(self.kg, c, max_chars)
            if p.key in tried:
                continue
            tried.add(p.key)
            base = {"source_id": p.source_id, "chunk_ids": list(p.chunk_ids)}
            if len(added) == self.cfg.max_extra_passages:
                skipped.append({**base, "claim_id": row["claim_id"], "reason": "Q8B_MAX_PASSAGES"})
                continue
            if extra + len(p.text) > self.cfg.max_extra_chars:
                skipped.append({**base, "claim_id": row["claim_id"], "reason": "Q8B_BUDGET"})
                continue
            label = f"P{len(selected) + 1}"
            new = {"label": label, **base, "kind": "q8b", "chars": len(p.text)}
            selected.append(new)
            added.append({**new, "claim_id": row["claim_id"]})
            texts.append(p.text)
            extra += len(p.text)
            for chunk_id in p.chunk_ids:
                label_of.setdefault(chunk_id, label)
        combined = PassageSelection(
            selected=selected,
            texts=texts,
            skipped=list(passages.skipped),
            chars_total=passages.chars_total + extra,
            covered=list(passages.covered),
            seed_labels=dict(passages.seed_labels),
        )
        return combined, added, skipped, extra

    # --- Q8b.5 -----------------------------------------------------------------------------------
    def printed_evidence(self, top: Sequence[ScoredPath], q8_labels: dict[str, str]) -> set[str]:
        """Evidence ids whose sentence the Q8 path block printed (spec 09 F2: a hop with a passage
        label prints its sentence the first time, later hops say "(same as above)")."""
        out: set[str] = set()
        for s in top:
            for hop in s.path.hops:
                if hop.kind != "claim" or hop.claim_id is None:
                    continue
                evidence_id = self.kg.claim[hop.claim_id].evidence_id
                if q8_labels.get(self.kg.evidence[evidence_id].chunk_id) is not None:
                    out.add(evidence_id)
        return out

    def related_facts(
        self, claims: list[dict[str, Any]], labels: dict[str, str], printed: set[str]
    ) -> str:
        """Hop format of Q8 (spec 09 F2), one claim after the other in ``claim_score`` order."""
        lines: list[str] = []
        seen = set(printed)
        for row in claims:
            claim = self.kg.claim[row["claim_id"]]
            evidence = self.kg.evidence[claim.evidence_id]
            label = labels.get(evidence.chunk_id)
            lines.append(self.renderer.claim_line(row["claim_id"]))
            text = shorten(evidence.text, self.renderer.evidence_max_chars)
            if label is None:
                lines.append(f'  Evidence: "{text}"')
            elif claim.evidence_id in seen:
                lines.append(f"  Evidence [{label}]: {SAME_AS_ABOVE}")
            else:
                seen.add(claim.evidence_id)
                lines.append(f'  Evidence [{label}]: "{text}"')
        return "\n".join(lines) if lines else NO_RELATED_FACTS

    # --- Q8b.0-Q8b.6 -----------------------------------------------------------------------------
    def run(
        self,
        question_id: str,
        question: str,
        plan: Plan | None,
        top: list[ScoredPath],
        passages: PassageSelection,
        q8: AnswerOutcome,
        seeds: dict[str | None, list[str]],
        failed_branches: Sequence[str | None],
    ) -> Q8bOutcome:
        queries = build_queries(self.kg, plan, top, failed_branches, question, self.cfg.max_queries)
        vectors_q = self.query_vectors(queries, question)
        seed_ids = [e for branch in seeds for e in seeds[branch]]
        bridges = [s.path.node for s in _order([s for s in top if s.path.partial])]
        entities = self.entity_candidates(vectors_q, seed_ids, bridges)
        printed_claims = {c for s in top for c in s.path.claim_ids}
        claims = self.select_claims(vectors_q, [e for e, _ in entities], printed_claims)
        combined, added, skipped, extra = self.add_passages(passages, claims)
        facts = self.related_facts(
            claims, combined.label_of, self.printed_evidence(top, passages.label_of)
        )
        options = answer_options(plan)
        version, system_t, user_t = self.templates[options is not None]
        values = {
            "question": question,
            "passages": render_passages(self.kg, combined),
            "paths": q8.paths_text,  # unchanged from Q8 (spec 10 section 6)
            "related_facts": facts,
        }
        if options is not None:
            values["options"] = options
        call = call_text(
            self.client,
            stage=STAGE,
            question_id=question_id,
            prompt_version=version,
            system=product_answer_prompt(fill(system_t, **values), self.config.answer.product_long_form),
            user=fill(user_t, **values),
        )
        limit = self.config.llm.num_ctx - self.config.answer.overflow_margin_tokens
        overflow = any(int(row.get("prompt_eval_count") or 0) >= limit for row in call.logs)
        error = None if call.ok else "LLM_ERROR"
        parser = postprocess_long if self.config.answer.product_long_form else postprocess
        answer = parser(call.raw_output) if call.ok else "unknown"
        trace = {
            "queries": queries,
            "entity_candidates": [[e, round(s, 6)] for e, s in entities],
            "claims_selected": [
                {"claim_id": r["claim_id"], "score": round(r["score"], 6), "sources": r["sources"]}
                for r in claims
            ],
            "passages_added": added,
            "passages_skipped": skipped,
            "passage_chars_added": extra,
            "related_facts": facts,
            "answer_options": options,
            "prompt": {"system": call.system, "user": call.user},
            **call.trace(),
            "answer": answer,
            "q8b_error": error,
            "context_overflow": overflow,
        }
        return Q8bOutcome(answer, call, error, overflow, extra, trace)
