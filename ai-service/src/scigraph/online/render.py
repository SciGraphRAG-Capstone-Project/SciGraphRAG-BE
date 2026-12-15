"""Q8.1-Q8.5: top-K paths, passage selection, path text, passage block, "Computed ..." lines
(spec 06, changed by spec 06b: passages (A), partial paths (B), seed passages (C)). Shared by
sg_node and sg_triple: nothing here depends on the seed function.
"""

from __future__ import annotations

import re
from collections import Counter
from collections.abc import Sequence
from dataclasses import dataclass
from typing import Any

from scigraph.online.ann import search_text
from scigraph.online.kg_memory import KGMemory
from scigraph.online.models import (
    CompareResult,
    Computed,
    Hop,
    IntersectionResult,
    PassageSelection,
    Path,
    Plan,
    ScoredPath,
    VerifyResult,
)

NO_PATHS = "(no paths found)"
NO_PASSAGES = "(no passages)"
SAME_AS_ABOVE = "(same as above)"  # spec 09 F2


def _order(paths: list[ScoredPath]) -> list[ScoredPath]:
    return sorted(paths, key=lambda s: (-s.final, s.path.path_id))


def _ensure(selected: list[ScoredPath], required: list[ScoredPath]) -> list[ScoredPath]:
    """Put every required path in the selection, replacing the lowest non-required ones."""
    chosen = list(selected)
    required_ids = {r.path_id for r in required}
    for r in required:
        if any(s.path_id == r.path_id for s in chosen):
            continue
        victims = [s for s in _order(chosen) if s.path_id not in required_ids]
        if victims:
            chosen.remove(victims[-1])
        chosen.append(r)
    return _order(chosen)


def has_partial_branch(ranked: dict[str | None, list[ScoredPath]]) -> bool:
    """A branch holds only partial paths (spec 06b 3.2: never mixed with complete ones)."""
    return any(paths and paths[0].path.partial for paths in ranked.values())


# --- Q8.1 ----------------------------------------------------------------------------------------
def select_top_k(
    plan: Plan | None,
    ranked: dict[str | None, list[ScoredPath]],
    computed: Computed | None,
    k: int,
) -> tuple[list[ScoredPath], list[ScoredPath]]:
    """Returns (selection best first, required paths in their priority order). A branch's paths
    are its complete paths, or its partial paths when the chain died (spec 06b 3.3)."""
    every = _order([s for paths in ranked.values() for s in paths])
    if plan is None or not every:
        return every[:k], every[:1]
    if plan.plan_type in ("LINEAR", "VERIFY"):
        selected = every[:k]
        required = every[:1]
        if isinstance(computed, VerifyResult):
            best: dict[str, ScoredPath] = {}
            for s in every:
                cls = computed.classes.get(s.path_id)
                if cls is not None:
                    best.setdefault(cls, s)
            required = [best[c] for c in ("N", "G") if c in best]
            selected = _ensure(selected, required)
        return selected, required
    k_eff = max(k, 2)
    firsts = [ranked[b][0] for b in ("a", "b") if ranked.get(b)]
    if plan.plan_type == "PARALLEL_COMPARE":
        return _ensure(every[:k_eff], firsts), firsts
    # CONVERGING
    if not isinstance(computed, IntersectionResult) or not computed.nodes:
        if has_partial_branch(ranked):  # spec 06b 3.3: rank 1 of each branch (D-M24-4)
            return _ensure(every[:k_eff], firsts), firsts
        return every[:k_eff], []
    by_id = {s.path_id: s for s in every}
    chosen: list[ScoredPath] = []
    for node in computed.nodes:
        for pid in (node.path_id_a, node.path_id_b):
            if len(chosen) < k_eff and pid in by_id and by_id[pid] not in chosen:
                chosen.append(by_id[pid])
    required = list(chosen)
    for s in every:
        if len(chosen) >= k_eff:
            break
        if s not in chosen:
            chosen.append(s)
    return chosen, required


# --- Q8.2 / Q8.4 (spec 06b A, C) ---------------------------------------------------------------
def ws(text: str) -> str:
    """Every whitespace run (newlines too) -> one space, stripped."""
    return re.sub(r"\s+", " ", text).strip()


def shorten(text: str, max_chars: int) -> str:
    """Spec 09 F2: ws(text); when longer than ``max_chars``, cut at the last word boundary before
    the limit (the kept part has at most ``max_chars`` characters) and add "…"."""
    s = ws(text)
    if len(s) <= max_chars:
        return s
    cut = s[: max_chars + 1].rfind(" ")
    head = s[:cut] if cut > 0 else s[:max_chars]
    return head.rstrip() + "…"


def chunk_text_for_prompt(kg: KGMemory, chunk_id: str) -> str:
    """Chunk text with every whitespace run (newlines too) turned into one space, stripped."""
    return ws(kg.chunk[chunk_id].text)


@dataclass(frozen=True, slots=True)
class Passage:
    key: tuple[str, ...]  # ("src", source_id) or ("win", source_id, first chunk, last chunk)
    source_id: str
    chunk_ids: tuple[str, ...]
    text: str


def _join_ws(kg: KGMemory, chunk_ids: Sequence[str]) -> str:
    return ws(" ".join(kg.chunk[c].text for c in chunk_ids))


def _full_text(kg: KGMemory, source_id: str, max_chars: int) -> str | None:
    """ws(Source text) when the Source is not longer than ``max_chars``, else None."""
    info = kg.source.get(source_id)
    if info is None:
        return None
    full = ws(info.text)
    return full if len(full) <= max_chars else None


def passage_text(kg: KGMemory, source_id: str, chunk_ids: Sequence[str], max_chars: int) -> str:
    """The printed text of a passage row: the whole Source when it is short enough, else its chunk
    window (also used by the evaluation, spec 06b 7)."""
    full = _full_text(kg, source_id, max_chars)
    return full if full is not None else _join_ws(kg, chunk_ids)


def passage_of(kg: KGMemory, chunk_id: str, max_chars: int) -> Passage:
    """Spec 06b 2.1: the whole Source when not longer than ``max_chars``, else the window of
    adjacent chunks grown from the chunk, one before then one after, while it fits."""
    s = kg.chunk[chunk_id].source_id
    order = kg.source_chunks.get(s) or [chunk_id]
    full = _full_text(kg, s, max_chars)
    if full is not None:
        return Passage(("src", s), s, tuple(order), full)
    i = order.index(chunk_id)
    win = [i]
    lo = hi = i
    while True:
        grew = False
        for j in (lo - 1, hi + 1):  # before, then after
            if 0 <= j < len(order):
                cand = sorted([*win, j])
                if len(_join_ws(kg, [order[k] for k in cand])) <= max_chars:
                    win = cand
                    lo, hi = min(win), max(win)
                    grew = True
        if not grew:
            break
    ids = tuple(order[k] for k in win)
    return Passage(("win", s, order[lo], order[hi]), s, ids, _join_ws(kg, ids))


def priority_paths(top: list[ScoredPath], required: list[ScoredPath]) -> list[ScoredPath]:
    """Required paths in their order, then the other top-K paths by rank (best first)."""
    seen = {s.path_id for s in required}
    return list(required) + [s for s in _order(top) if s.path_id not in seen]


def seed_sources(kg: KGMemory, entity_id: str, limit: int) -> list[str]:
    """Spec 06b 4.2: Sources of the seed's claims (through their evidence) and Sources whose title
    without a final "(...)" has the seed's name or alias key; title match first, then more claims
    of the seed in the Source, then source_id."""
    info = kg.entity.get(entity_id)
    if info is None or limit <= 0:
        return []
    claim_ids = {cid for cid, _ in kg.out.get(entity_id, ())}
    claim_ids |= {cid for cid, _ in kg.in_.get(entity_id, ())}
    counts: Counter[str] = Counter()
    for cid in sorted(claim_ids):
        evidence_ids = kg.claim[cid].evidence_ids
        for source_id in {kg.evidence[e].source_id for e in evidence_ids if e in kg.evidence}:
            counts[source_id] += 1
    titled = {s for key in info.keys if key for s in kg.by_title_key.get(key, ())}
    cands = [s for s in set(counts) | titled if kg.source_chunks.get(s)]
    cands.sort(key=lambda s: (s not in titled, -counts[s], s))
    return cands[:limit]


def seed_chunks(
    kg: KGMemory,
    branches: list[str | None],
    seeds: dict[str | None, list[str]],
    ranked: dict[str | None, list[ScoredPath]],
    per_seed: int,
) -> list[tuple[str, str]]:
    """Spec 06b 4.1-4.3: (seed, first chunk of a chosen Source) for every seed of a branch that has
    seeds but no path at all; branches in plan order, seeds in selected_all order. Synonym nodes
    added at Q4.3 are not seeds here."""
    out: list[tuple[str, str]] = []
    for branch in branches:
        if ranked.get(branch):
            continue
        for seed in seeds.get(branch) or []:
            for source_id in seed_sources(kg, seed, per_seed):
                out.append((seed, kg.source_chunks[source_id][0]))
    return out


def entity_pages(kg: KGMemory, entity_id: str, limit: int) -> list[str]:
    """Spec 09 F7 ``entity_page``: Sources whose title without a final "(...)" has the node's name
    or alias key, smallest source_id first, at most ``limit``. A value entity has no page."""
    info = kg.entity.get(entity_id)
    if info is None or info.is_value or limit <= 0:
        return []
    cands = {s for key in info.keys if key for s in kg.by_title_key.get(key, ())}
    return sorted(s for s in cands if kg.source_chunks.get(s))[:limit]


def entity_chunks(
    kg: KGMemory, required: Sequence[ScoredPath], per_node: int
) -> list[tuple[str, str]]:
    """Spec 09 F7: (node, first chunk of its page) for the nodes of the required paths, paths in
    their order, nodes in path order (seed, then the end of every hop). A node reached through a
    synonym hop is skipped when the node before it has a page; a node is taken once (D-M28-3)."""
    out: list[tuple[str, str]] = []
    seen: set[str] = set()
    if per_node <= 0:
        return out
    for p in required:
        nodes: list[tuple[str, Hop | None]] = [(p.path.seed_entity, None)]
        nodes += [(hop.to_entity, hop) for hop in p.path.hops]
        previous_has_page = False
        for entity_id, hop in nodes:
            pages = entity_pages(kg, entity_id, per_node)
            skip = hop is not None and hop.kind == "synonym" and previous_has_page
            previous_has_page = bool(pages)
            if skip or entity_id in seen:
                continue
            seen.add(entity_id)
            out += [(entity_id, kg.source_chunks[s][0]) for s in pages]
    return out


def select_passages(
    kg: KGMemory,
    top: list[ScoredPath],
    required: list[ScoredPath],
    max_passages: int,
    char_budget: int,
    max_chars: int,
    seeds: Sequence[tuple[str, str]] = (),
    entities: Sequence[tuple[str, str]] = (),
) -> PassageSelection:
    """Spec 06b 2.2 and spec 09 F7 (order replacing 06b 4.3): hop chunks of the required paths,
    then of the other top-K paths, then the pages of the required-path nodes (``entities``, kind
    "entity"), then the seed chunks. A chunk already inside a chosen passage reuses its label;
    passages are never cut; a passage skipped once is not tried again."""
    items: list[tuple[str, str, str | None]] = []  # (kind, chunk_id, seed)
    for p in priority_paths(top, required):
        kind = "partial" if p.path.partial else "path"
        for hop in p.path.hops:
            if hop.kind == "claim" and hop.claim_id is not None:
                items.append((kind, kg.claim_chunk(hop.claim_id), None))
    items += [("entity", chunk_id, None) for _, chunk_id in entities]
    items += [("seed", chunk_id, seed) for seed, chunk_id in seeds]
    selected: list[dict[str, Any]] = []
    texts: list[str] = []
    skipped: list[dict[str, Any]] = []
    label_of: dict[str, str] = {}
    covered: dict[str, list[str]] = {}
    seed_labels: dict[str, list[str]] = {}
    tried: set[tuple[str, ...]] = set()
    chars = 0
    for kind, c, seed in items:
        label = label_of.get(c)
        if label is None:
            p = passage_of(kg, c, max_chars)
            if p.key in tried:
                continue
            tried.add(p.key)
            row: dict[str, Any] = {"source_id": p.source_id, "chunk_ids": list(p.chunk_ids)}
            if len(selected) == max_passages:
                skipped.append({**row, "reason": "MAX_CHUNKS"})
                continue
            if chars + len(p.text) > char_budget:
                skipped.append({**row, "reason": "BUDGET"})
                continue
            new_label = f"P{len(selected) + 1}"
            selected.append({"label": new_label, **row, "kind": kind, "chars": len(p.text)})
            texts.append(p.text)
            chars += len(p.text)
            for chunk_id in p.chunk_ids:
                label_of.setdefault(chunk_id, new_label)
            label = label_of[c]
        if c not in covered.setdefault(label, []):
            covered[label].append(c)
        if seed is not None and label not in seed_labels.setdefault(seed, []):
            seed_labels[seed].append(label)
    return PassageSelection(
        selected=selected,
        texts=texts,
        skipped=skipped,
        chars_total=chars,
        covered=[c for row in selected for c in covered.get(row["label"], [])],
        seed_labels={k: v for k, v in seed_labels.items() if v},
    )


def render_passages(kg: KGMemory, passages: PassageSelection) -> str:
    blocks = [
        f"[{row['label']}] {kg.source_title(row['source_id'])}\n{text}"
        for row, text in zip(passages.selected, passages.texts, strict=True)
    ]
    return "\n\n".join(blocks) if blocks else NO_PASSAGES


def seed_lines(kg: KGMemory, passages: PassageSelection) -> list[str]:
    """Spec 06b 4.4: one line per seed with a chosen passage, in the order the seeds were taken."""
    return [
        f"No path found from {kg.name(seed)}; passages about it: "
        + ", ".join(f"[{label}]" for label in labels)
        for seed, labels in passages.seed_labels.items()
    ]


def context_kind(
    branches: list[str | None],
    ranked: dict[str | None, list[ScoredPath]],
    passages: PassageSelection,
) -> str:
    """Spec 06b 6.1: partial (a branch has only partial paths), full (every branch has complete
    paths), seed (seed passages were printed), none (D-M24-7)."""
    if has_partial_branch(ranked):
        return "partial"
    if branches and all(ranked.get(b) for b in branches):
        return "full"
    if passages.seed_labels:
        return "seed"
    return "none"


# --- Q8.3 ----------------------------------------------------------------------------------------
class Renderer:
    def __init__(self, kg: KGMemory, evidence_max_chars: int = 300) -> None:
        self.kg = kg
        self.evidence_max_chars = evidence_max_chars  # answer.evidence_max_chars (spec 09 F2)

    def claim_line(self, claim_id: str) -> str:
        """Always the claim's own direction subject -> object, whatever the walk direction."""
        claim = self.kg.claim[claim_id]
        return f"{self.kg.name(claim.subject)} –{claim.predicate}→ {self.kg.name(claim.object)}"

    def synonym_line(self, hop: Hop) -> str:
        weight = self.kg.synonym[hop.synonym_id].weight if hop.synonym_id else 0.0
        return (
            f"{self.kg.name(hop.from_entity)} may refer to the same entity as "
            f"{self.kg.name(hop.to_entity)} (similarity {weight:.2f})"
        )

    def hop_lines(
        self, hop: Hop, labels: dict[str, str], printed: set[str] | None = None
    ) -> list[str]:
        """Spec 09 F2: the evidence sentence (shortened) is printed the first time its
        evidence_id appears in the path block; later hops citing a passage say "(same as
        above)". A hop without a passage label always prints the sentence."""
        if hop.kind == "synonym":
            return [self.synonym_line(hop)]
        assert hop.claim_id is not None
        claim = self.kg.claim[hop.claim_id]
        evidence = self.kg.evidence[claim.evidence_id]
        label = labels.get(evidence.chunk_id)
        line = self.claim_line(hop.claim_id)
        if label is None:
            return [line, f'  Evidence: "{shorten(evidence.text, self.evidence_max_chars)}"']
        seen = printed if printed is not None else set()
        if claim.evidence_id in seen:
            return [line, f"  Evidence [{label}]: {SAME_AS_ABOVE}"]
        seen.add(claim.evidence_id)
        text = shorten(evidence.text, self.evidence_max_chars)
        return [line, f'  Evidence [{label}]: "{text}"']

    def inline(self, path: Path) -> str:
        parts = [
            self.synonym_line(h) if h.kind == "synonym" else self.claim_line(h.claim_id or "")
            for h in path.hops
        ]
        return " ; ".join(parts)

    def path_block(
        self,
        rank: int,
        scored: ScoredPath,
        labels: dict[str, str],
        plan: Plan | None = None,
        printed: set[str] | None = None,
    ) -> str:
        path = scored.path
        chain = (plan.chains().get(path.branch) or []) if plan is not None else []
        if not path.partial:
            lines = [f"Path {rank} (score {scored.final:.2f}):"]
        else:  # spec 06b 3.4
            lines = [
                f"Partial path {rank} (score {scored.final:.2f}), stops after step "
                f"{path.completed_steps} of {len(chain)}:"
            ]
        for hop in path.hops:
            lines += self.hop_lines(hop, labels, printed)
        if path.partial and path.completed_steps < len(chain):
            step = chain[path.completed_steps]
            lines.append(f"  Missing step: {search_text(self.kg, step, path.binding_map)}")
        return "\n".join(lines)

    def render(
        self,
        selected: list[ScoredPath],
        passages: PassageSelection | None = None,
        plan: Plan | None = None,
    ) -> tuple[str, list[str]]:
        """rank 1 = best. Printed by ascending score (best last); partial paths before complete
        ones, each group by ascending score (spec 06b 3.4). Returns (text, printed ids)."""
        labels = passages.label_of if passages is not None else {}
        ordered = _order(selected)
        blocks = [(i + 1, s) for i, s in enumerate(ordered)]
        blocks.reverse()
        blocks = [b for b in blocks if b[1].path.partial] + [
            b for b in blocks if not b[1].path.partial
        ]
        printed: set[str] = set()  # evidence ids already printed, in printing order (09 F2)
        text = "\n\n".join(self.path_block(rank, s, labels, plan, printed) for rank, s in blocks)
        return text, [s.path_id for _, s in blocks]

    # --- Q8.5 --------------------------------------------------------------------------------
    def _branch_side(self, plan: Plan, top: ScoredPath, value: str) -> str:
        start = self.kg.name(top.path.seed_entity)
        chain = plan.chains().get(top.path.branch) or []
        if len(chain) >= 2:
            mid = top.path.binding_map.get(chain[0].target_variable)
            if mid is not None:
                return f"{start} → {self.kg.name(mid)} = {value}"
        return f"{start} = {value}"

    def not_available_lines(
        self,
        plan: Plan,
        ranked: dict[str | None, list[ScoredPath]],
        expected: str | None,
    ) -> list[str]:
        """Spec 06b 3.5: computed = None because a branch has only partial paths."""
        branch = next(
            (
                b
                for b in plan.chains()
                if not ranked.get(b) or ranked[b][0].path.partial  # type: ignore[index]
            ),
            None,
        )
        if plan.plan_type == "PARALLEL_COMPARE":
            return [
                f"Computed comparison ({plan.compare_attribute}, {plan.compare_op}): "
                f"not available (branch {branch} has no complete path)"
            ]
        if plan.plan_type == "VERIFY":
            name = self.kg.name(expected) if expected else (plan.expected_entity_mention or "")
            return [f"Computed check (expected: {name}): not available (no complete path)"]
        if plan.plan_type == "CONVERGING":
            return [f"Computed intersection: not available (branch {branch} has no complete path)"]
        return []

    def computation_lines(
        self,
        plan: Plan | None,
        ranked: dict[str | None, list[ScoredPath]],
        computed: Computed | None,
        expected: str | None = None,
    ) -> list[str]:
        """The lines computed by code (Q8.5), always printed after the paths."""
        if plan is None:
            return []
        if computed is None:
            if has_partial_branch(ranked):
                return self.not_available_lines(plan, ranked, expected)
            return []
        if isinstance(computed, CompareResult):
            tops = {b: ranked[b][0] for b in ("a", "b") if ranked.get(b)}
            if len(tops) < 2:
                return []
            values = {b: computed.values[b].normalized or "" for b in ("a", "b")}
            side_a = self._branch_side(plan, tops["a"], values["a"])
            side_b = self._branch_side(plan, tops["b"], values["b"])
            attribute, op = computed.attribute, computed.op
            if computed.status != "OK":
                return [
                    f"Computed comparison ({attribute}, {op}): not comparable ({side_a} ; {side_b})"
                ]
            if op == "EQUALS":
                verdict = "yes" if computed.equal else "no"
                return [
                    f"Computed comparison ({attribute}, EQUALS):",
                    f"{side_a} ; {side_b} → {verdict}",
                ]
            winner = self.kg.name(computed.winner_entity or "")
            if any(len(chain) >= 2 for chain in plan.chains().values()):
                return [
                    f"Computed comparison ({attribute}, {op}):",
                    f"{side_a} ; {side_b}",
                    f"→ {op} = {winner}",
                ]
            return [
                f"Computed comparison ({attribute}, {op}):",
                f"{side_a} ; {side_b} → {op} = {winner}",
            ]
        if isinstance(computed, VerifyResult):
            expected_name = (
                self.kg.name(computed.expected_entity)
                if computed.expected_entity
                else (computed.expected_mention or "")
            )
            lines = [f"Computed check (expected: {expected_name}): {computed.status}"]
            by_id = {s.path_id: s for paths in ranked.values() for s in paths}
            ordered = _order([by_id[p] for p in computed.matched_path_ids if p in by_id])
            for cls, label in (("N", "supporting"), ("G", "negating")):
                best = next((s for s in ordered if computed.classes.get(s.path_id) == cls), None)
                if best is not None:
                    lines.append(f"- {label} path: {self.inline(best.path)}")
            return lines
        if isinstance(computed, IntersectionResult):
            if not computed.nodes:
                return ["Computed intersection: none"]
            parts = [
                f"{self.kg.name(n.entity_id)} (score {n.score:.2f})" for n in computed.nodes[:3]
            ]
            return ["Computed intersection: " + ", ".join(parts)]
        return []


def printed_path_info(kg: KGMemory, selected: list[ScoredPath]) -> list[dict[str, Any]]:
    """Per printed path: nodes, hops, claims and chunks, for the evaluation (AIC, chains)."""
    return [
        {
            "path_id": s.path_id,
            "seed_entity": s.path.seed_entity,
            "nodes": s.path.nodes,
            "hops": [[h.kind, h.from_entity, h.to_entity] for h in s.path.hops],
            "claim_ids": s.path.claim_ids,
            "chunk_ids": [h.chunk_id for h in s.path.claim_hops],
            "final": s.final,
            "partial": s.path.partial,
            "completed_steps": s.path.completed_steps,
        }
        for s in _order(selected)
    ]
