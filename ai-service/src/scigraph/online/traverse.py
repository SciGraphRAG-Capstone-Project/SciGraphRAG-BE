"""Q6: plan-guided traversal over CLAIM_LINK (spec 05 Q6). No LLM call.

Each chain (one for LINEAR/VERIFY, one per branch otherwise) is walked independently. A
SYNONYM_OF hop is not a step; a path uses at most ``max_synonym_per_path`` of them. Edges are
walked in both directions and the target kind is always checked (fixed since 23/11/2026). Claims
with a negated predicate_key are never dropped here (spec 05 Q6.5).
"""

from __future__ import annotations

import re
from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Any

from scigraph.online.ann import TripleANN
from scigraph.online.config import OnlineConfig
from scigraph.online.kg_memory import KGMemory
from scigraph.online.models import Hop, Path, Plan, Step
from scigraph.online.synonym import SynonymFilter
from scigraph.online.textkey import contains_key, name_key
from scigraph.text.normalize import FULL_DATE_PATTERNS, normalize_value

REASONS = ("low_rel_sim", "loop", "kind_mismatch", "constraint")


@dataclass(frozen=True, slots=True)
class Candidate:
    claim_id: str
    target: str
    direction: str  # "out" | "in"
    via_synonym: str | None = None
    synonym_node: str | None = None


@dataclass
class Rejection:
    path_id: str
    claim_id: str
    target: str
    rel: float
    reasons: list[str]

    @property
    def reason(self) -> str:
        return self.reasons[0]

    def as_dict(self) -> dict[str, Any]:
        return {
            "path_id": self.path_id,
            "claim_id": self.claim_id,
            "target": self.target,
            "rel_sim": round(self.rel, 6),
            "reason": self.reason,
        }


@dataclass
class ChainResult:
    branch: str | None
    paths: list[Path]  # complete paths, or the partial paths of a chain that died (spec 06b B)
    failure_code: str | None
    steps: list[dict[str, Any]] = field(default_factory=list)  # trace per step
    rejected: list[Rejection] = field(default_factory=list)  # every rejection (not written)
    completed_steps: int | None = None  # dead chain: steps walked before it died

    def trace(self) -> dict[str, Any]:
        row: dict[str, Any] = {"failure_code": self.failure_code, "steps": self.steps}
        if self.failure_code is not None:
            row["partial_paths"] = len(self.paths)
            row["completed_steps"] = self.completed_steps
        return row


@dataclass
class TraversalResult:
    paths: dict[str | None, list[Path]]
    codes: list[str]
    chains: dict[str | None, ChainResult]

    def trace(self) -> dict[str, Any]:
        return {str(branch): chain.trace() for branch, chain in self.chains.items()}


def prefix_scores(
    paths: list[Path], config: OnlineConfig, chunk_cos: Callable[[str], float]
) -> dict[str, float]:
    """Q6.7: the Q7.1 formula on (possibly partial) paths of one set."""
    from scigraph.online.scoring import path_components

    if not paths:
        return {}
    resources = [p.resource for p in paths]
    low, high = min(resources), max(resources)
    s = config.scoring
    scores = {}
    for p in paths:
        flow = 0.5 if high == low else (p.resource - low) / (high - low)
        semantic, chunk_sim = path_components(p, chunk_cos)
        scores[p.path_id] = s.w_flow * flow + s.w_semantic * semantic + s.w_chunk * chunk_sim
    return scores


class Traverser:
    def __init__(
        self,
        config: OnlineConfig,
        kg: KGMemory,
        vectors: Any,
        ann: TripleANN,
        synonyms: SynonymFilter | None = None,
    ) -> None:
        self.config = config
        self.cfg = config.traverse
        self.kg = kg
        self.vectors = vectors
        self.ann = ann
        self.synonyms = synonyms or SynonymFilter(self.cfg.synonym_min_weight)  # spec 09 F3

    # --- Q6.4 ----------------------------------------------------------------------------------
    def candidates(self, p: Path) -> list[Candidate]:
        n = p.node
        found: list[Candidate] = []
        seen: set[tuple[str, str, str | None]] = set()

        def add(node: str, via: str | None) -> None:
            edges = [(cid, obj, "out") for cid, obj in self.kg.out.get(node, ())]
            edges += [(cid, subj, "in") for cid, subj in self.kg.in_.get(node, ())]
            for cid, target, direction in edges:
                key = (cid, target, via)
                if key in seen:
                    continue
                seen.add(key)
                found.append(
                    Candidate(cid, target, direction, via, node if via is not None else None)
                )

        add(n, None)
        used = sum(1 for hop in p.hops if hop.kind == "synonym")
        if used < self.cfg.max_synonym_per_path:
            for other, _, sid in self.synonyms.edges(self.kg, n):  # spec 09 F3
                add(other, sid)
        return found

    # --- Q6.5, Q6.6 ----------------------------------------------------------------------------
    def _neighbour_values(self, entity_id: str) -> list[str]:
        values = []
        for other in self.kg.neighbours(entity_id):
            info = self.kg.entity[other]
            if info.is_value and info.normalized_value:
                values.append(info.normalized_value)
        return values

    def constraint_ok(self, step: Step, cand: Candidate) -> bool:
        evidence = self.kg.evidence[self.kg.claim[cand.claim_id].evidence_id].text
        for c in step.constraints:
            if c.type == "year":
                year = re.search(r"\d{4}", c.value)
                if year is None:
                    return False
                y = year.group(0)
                by_text = re.search(rf"(?<!\d){y}(?!\d)", evidence) is not None
                by_entity = any(v.startswith(y) for v in self._neighbour_values(cand.target))
            elif c.type == "date":
                wanted = normalize_value(c.value)
                dates = {
                    normalize_value(m.group(0))
                    for p in FULL_DATE_PATTERNS
                    for m in p.finditer(evidence)
                }
                by_text = wanted in dates
                by_entity = wanted in self._neighbour_values(cand.target)
            else:  # place, number
                key = name_key(c.value)
                by_text = contains_key(evidence, c.value)
                by_entity = bool(key) and any(
                    key in self.kg.entity[o].keys for o in self.kg.neighbours(cand.target)
                )
            if not (by_text or by_entity):
                return False
        return True

    def reasons(self, p: Path, step: Step, cand: Candidate, rel: float) -> list[str]:
        found = []
        if rel < self.cfg.tau_rel:
            found.append("low_rel_sim")
        visited = set(p.nodes)
        if cand.target in visited or (
            cand.synonym_node is not None and cand.synonym_node in visited
        ):
            found.append("loop")
        is_value = self.kg.entity[cand.target].is_value
        if (step.answer_kind == "value") != is_value:
            found.append("kind_mismatch")
        if step.constraints and not self.constraint_ok(step, cand):
            found.append("constraint")
        return found

    # --- Q6.3 ----------------------------------------------------------------------------------
    def extend(self, p: Path, cand: Candidate, step: Step, rel: float, resource: float) -> Path:
        hops: list[Hop] = []
        origin = p.node
        if cand.via_synonym is not None:
            assert cand.synonym_node is not None
            hops.append(
                Hop(
                    kind="synonym",
                    from_entity=origin,
                    to_entity=cand.synonym_node,
                    direction="syn",
                    synonym_id=cand.via_synonym,
                )
            )
            origin = cand.synonym_node
        hops.append(
            Hop(
                kind="claim",
                from_entity=origin,
                to_entity=cand.target,
                direction=cand.direction,  # type: ignore[arg-type]
                claim_id=cand.claim_id,
                step_id=step.step_id,
                rel_sim=rel,
                negated=self.kg.claim[cand.claim_id].negated,
                chunk_id=self.kg.claim_chunk(cand.claim_id),
            )
        )
        return p.extended(hops, step.target_variable, cand.target, resource)

    def traverse_chain(
        self,
        chain: list[Step],
        start_paths: list[Path],
        branch: str | None,
        chunk_cos: Callable[[str], float] | None = None,
    ) -> ChainResult:
        cfg = self.cfg
        frontier = sorted(start_paths, key=lambda p: p.path_id)
        result = ChainResult(branch, [], None)
        detail_floor = cfg.tau_rel - 0.10
        for i, step in enumerate(chain):
            nxt: list[Path] = []
            rejected: list[Rejection] = []
            synonym_uses = 0
            for p in frontier:
                q, rank, _ = self.ann.ann_for(
                    self.ann.search_text(step, p.binding_map), step.step_id
                )
                ok: list[tuple[Candidate, float]] = []
                for cand in self.candidates(p):
                    rel = float(self.vectors.cos("triple_context", q, [cand.claim_id])[0])
                    why = self.reasons(p, step, cand, rel)
                    if why:
                        rejected.append(Rejection(p.path_id, cand.claim_id, cand.target, rel, why))
                        continue
                    ok.append((cand, rel))
                kept = sorted(
                    ok,
                    key=lambda item: (
                        -item[1],
                        rank.get(item[0].claim_id, 10**9),
                        item[0].claim_id,
                        item[0].via_synonym or "",
                    ),
                )[: cfg.max_edges_per_node]
                for cand, rel in kept:
                    synonym_uses += int(cand.via_synonym is not None)
                    nxt.append(self.extend(p, cand, step, rel, p.resource / len(kept)))
            merged: dict[str, Path] = {}
            for path in nxt:  # same path_id: keep one, ADD the resources
                if path.path_id in merged:
                    old = merged[path.path_id]
                    merged[path.path_id] = old.with_resource(old.resource + path.resource)
                else:
                    merged[path.path_id] = path
            nxt = list(merged.values())
            budget_hit = len(nxt) > cfg.max_partial_paths
            if budget_hit:
                scores = prefix_scores(nxt, self.config, chunk_cos or (lambda _c: 0.0))
                nxt = sorted(nxt, key=lambda p: (-scores[p.path_id], p.path_id))[
                    : cfg.max_partial_paths
                ]
            counts = {reason: 0 for reason in REASONS}
            for r in rejected:
                counts[r.reason] += 1
            result.rejected += rejected
            result.steps.append(
                {
                    "step_id": step.step_id,
                    "paths_in": len(frontier),
                    "paths_out": len(nxt),
                    "budget_hit": budget_hit,
                    "synonym_uses": synonym_uses,
                    "rejected": [r.as_dict() for r in rejected if r.rel >= detail_floor],
                    "rejected_counts": {k: v for k, v in counts.items() if v},
                }
            )
            if not nxt:
                # spec 06b 3.1: the paths that finished steps 0..i-1 are kept as partial paths
                # (none when the first step dies); the failure code does not change.
                result.paths = [p.as_partial() for p in frontier] if i > 0 else []
                result.completed_steps = i
                result.failure_code = self._failure_code(i, step, rejected, branch)
                return result
            frontier = sorted(nxt, key=lambda p: p.path_id)
        result.paths = frontier
        return result

    @staticmethod
    def _failure_code(i: int, step: Step, rejected: list[Rejection], branch: str | None) -> str:
        if step.constraints and any(r.reasons == ["constraint"] for r in rejected):
            code = "CONSTRAINT_REJECTED"
        elif i == 0:
            code = "NO_FIRST_HOP"
        else:
            code = "MISSING_REQUIRED_HOP"
        return f"{code}@{branch}" if branch else code

    def traverse_plan(
        self,
        plan: Plan,
        starts: dict[str | None, list[Path]],
        chunk_cos: Callable[[str], float] | None = None,
    ) -> TraversalResult:
        chains: dict[str | None, ChainResult] = {}
        for branch, chain in plan.chains().items():
            chains[branch] = self.traverse_chain(chain, starts.get(branch, []), branch, chunk_cos)
        codes = [c.failure_code for c in chains.values() if c.failure_code]
        return TraversalResult({b: c.paths for b, c in chains.items()}, codes, chains)
