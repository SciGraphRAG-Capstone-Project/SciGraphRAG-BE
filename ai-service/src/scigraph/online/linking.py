"""Q4: seed entity selection (spec 04 Q4). No LLM call.

``Linker.link`` is the by-node procedure (Q4.2) of the control sg_node; the proposed sg_triple
replaces it for root steps by ``linking_triple.link_triple`` (spec 04b) and uses it as fallback and
for the expected entity of VERIFY. Everything else here (Q4.3-Q4.5) is shared. Since 27/11/2026 Q4
has no chunk candidates: the pool of Q4.2 step 2 is name ANN | alias, and the question vector is
Q5.0 (``ann.TripleANN.question_vector``).
"""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Any

from rapidfuzz.distance import JaroWinkler

from scigraph.online.config import OnlineConfig
from scigraph.online.kg_memory import KGMemory, strip_paren
from scigraph.online.models import Hop, LinkCandidate, Path, Plan, SeedLink, Step
from scigraph.online.synonym import SynonymFilter
from scigraph.text.normalize import is_value_surface, name_key, normalize_value

JWFunction = Callable[[str, str], float]


def jaro_winkler(a: str, b: str) -> float:
    return float(JaroWinkler.similarity(a, b, prefix_weight=0.1))


def mention_keys(mention: str) -> list[str]:
    """Spec 09 F4.1: ``name_key`` of the mention, then of the mention without one final "(...)"
    group when that key differs ("Boogeyman (Film)" -> also "BOOGEYMAN")."""
    keys = [name_key(mention)]
    stripped = strip_paren(mention)
    if stripped and name_key(stripped) != keys[0]:
        keys.append(name_key(stripped))
    return keys


def _union(table: dict[str, list[str]], keys: list[str]) -> list[str]:
    """Entities of every key, in key order, without duplicates."""
    out: list[str] = []
    for key in keys:
        out += [e for e in table.get(key, []) if e not in out]
    return out


@dataclass
class LinkOutcome:
    links: list[SeedLink]
    starts: dict[str | None, list[Path]]  # branch -> start paths (every seed, every synonym)
    seeds: dict[str | None, list[str]]  # branch -> selected root entities (selected_all)
    expected: str | None
    failure_code: str | None
    trace: dict[str, Any] = field(default_factory=dict)


SeedFunction = Callable[[str, Step, "str | None"], SeedLink]


class Linker:
    def __init__(
        self,
        config: OnlineConfig,
        kg: KGMemory,
        vectors: Any,
        encoder: Any,
        *,
        jw: JWFunction = jaro_winkler,
        triple_ann: Any = None,
        synonyms: SynonymFilter | None = None,
    ) -> None:
        self.config = config
        self.cfg = config.linking
        self.kg = kg
        self.vectors = vectors
        self.encoder = encoder
        self.jw = jw
        self.triple_ann = triple_ann  # Q5 TripleANN; sg_triple reads the root step hits from it
        # spec 09 F3; the pipeline shares one filter with Q6.4 and resets it per question
        self.synonyms = synonyms or SynonymFilter(config.traverse.synonym_min_weight)
        self._mention_vectors: dict[str, Any] = {}
        self.triple_trace: list[dict[str, Any]] = []

    def reset(self) -> None:
        """Called once per question: mention vectors are cached within one question only."""
        self._mention_vectors = {}
        self.triple_trace = []

    def mention_vector(self, mention: str) -> Any:
        """A mention is embedded at most once per question, never with the query instruction."""
        if mention not in self._mention_vectors:
            self._mention_vectors[mention] = self.encoder.encode(mention, instruction=None)
        return self._mention_vectors[mention]

    def name_jw(self, mention_key: str, entity_id: str) -> float:
        info = self.kg.entity[entity_id]
        names = [info.canonical_name, *info.aliases]
        return max(self.jw(mention_key, name_key(n)) for n in names)

    # --- Q4.2 --------------------------------------------------------------------------------
    def _value(self, mention: str, base: dict[str, Any]) -> SeedLink:
        cands = self.kg.by_value.get(normalize_value(mention), [])
        if len(cands) == 1:
            return SeedLink(**base, method="value", selected=cands[0], selected_all=[cands[0]])
        if len(cands) > 1:
            return SeedLink(
                **base,
                method="abstain",
                abstain_reason="value_ambiguous",
                candidates=[LinkCandidate(entity_id=e) for e in cands],
            )
        return SeedLink(**base, method="none")

    def link(self, mention: str, role: str = "root", branch: str | None = None) -> SeedLink:
        base: dict[str, Any] = {"mention": mention, "role": role, "branch": branch}
        cfg = self.cfg
        keys = mention_keys(mention)  # spec 09 F4.1
        mk = keys[0]  # Jaro-Winkler on the first key, as before
        # step 0: value
        if is_value_surface(mention):
            return self._value(mention, base)
        # step 1: exact canonical name_key (the K6 merge key, as PathRAG) of any key -> settled
        cands = _union(self.kg.by_name_key, keys)
        if len(cands) == 1:
            return SeedLink(**base, method="name_exact", selected=cands[0], selected_all=[cands[0]])
        if len(cands) > 1:
            return SeedLink(
                **base,
                method="abstain",
                abstain_reason="name_ambiguous",
                candidates=[LinkCandidate(entity_id=e) for e in cands],
            )
        # step 2: scoring (an alias does not settle)
        q = self.mention_vector(mention)
        k = cfg.name_ann_k
        ann_ids = [
            e
            for e, _ in self.vectors.ann("entity_name", q, k * cfg.ann_overfetch)
            if e in self.kg.entity
        ][:k]
        alias_ids = _union(self.kg.by_alias_key, keys)
        pool = sorted(set(ann_ids) | set(alias_ids))  # name ANN | alias, ordered by ID
        scored: list[LinkCandidate] = []
        for e in pool:
            info = self.kg.entity[e]
            if info.is_value:
                continue  # a name mention never links to a value entity
            alias_hit = any(k in info.alias_keys for k in keys)
            if len(mention) < cfg.short_mention_len and not (alias_hit or info.name_key in keys):
                continue  # short mention: exact name or alias only
            cos = float(self.vectors.cos("entity_name", q, [e])[0])
            jw = self.name_jw(mk, e)
            score = cfg.w_cos * cos + cfg.w_jw * jw + cfg.w_alias * float(alias_hit)
            scored.append(
                LinkCandidate(
                    entity_id=e,
                    cos=cos,
                    jw=jw,
                    alias_hit=alias_hit,
                    score=score,
                )
            )
        base["candidates"] = scored
        kept = sorted(
            (c for c in scored if (c.score or 0.0) >= cfg.s_min),
            key=lambda c: (-(c.score or 0.0), c.entity_id),
        )
        if not kept:
            return SeedLink(**base, method="none")
        if len(kept) >= 2 and (kept[0].score or 0.0) - (kept[1].score or 0.0) < cfg.abstain_margin:
            return SeedLink(**base, method="abstain", abstain_reason="margin")
        chosen = kept[0].entity_id
        return SeedLink(**base, method="scored", selected=chosen, selected_all=[chosen])

    def link_root(self, mention: str, root: Step, branch: str | None) -> SeedLink:
        """sg_node seed function: Q4.2 for the mention of the root step."""
        return self.link(mention, "root", branch)

    # --- Q4.3 ----------------------------------------------------------------------------------
    def start_paths(self, branch: str | None, seeds: list[str]) -> tuple[list[Path], list[str]]:
        """Per seed: a plain start path + one start path per synonym (hop S ⇢ E) not skipped by
        spec 09 F3. Every start path of the branch gets the resource 1 / (number of start paths
        of the branch)."""
        plans: list[tuple[str, tuple[Hop, ...]]] = []
        added: list[str] = []
        for seed in seeds:
            plans.append((seed, ()))
            for other, _, sid in self.synonyms.edges(self.kg, seed):
                hop = Hop(
                    kind="synonym",
                    from_entity=seed,
                    to_entity=other,
                    direction="syn",
                    synonym_id=sid,
                )
                plans.append((seed, (hop,)))
                if other not in added:
                    added.append(other)
        resource = 1.0 / len(plans) if plans else 0.0
        return [Path.start(branch, seed, resource, hops) for seed, hops in plans], added

    # --- Q4.1, Q4.4, Q4.5 ----------------------------------------------------------------------
    def link_all(self, plan: Plan, seed_fn: SeedFunction | None = None) -> LinkOutcome:
        seed_fn = seed_fn or self.link_root
        links: list[SeedLink] = []
        starts: dict[str | None, list[Path]] = {}
        seeds: dict[str | None, list[str]] = {}
        failure = None
        for branch, chain in plan.chains().items():
            root = next((s for s in chain if not s.depends_on), chain[0] if chain else None)
            if root is None:
                continue
            link = seed_fn(root.source_entity_mention, root, branch)
            if link.ok:
                paths, added = self.start_paths(branch, link.selected_all)
                link = link.model_copy(update={"synonym_added": added})
                starts[branch] = paths
                seeds[branch] = list(link.selected_all)
            else:
                failure = "NO_SEED_ENTITY"
            links.append(link)
        expected = None
        if plan.plan_type == "VERIFY" and plan.expected_entity_mention:
            link = self.link(plan.expected_entity_mention, "expected", None)  # no synonyms
            if link.ok:
                expected = link.selected
            links.append(link)
        trace: dict[str, Any] = {"links": [link.model_dump(mode="json") for link in links]}
        if self.triple_trace:
            trace["triple"] = list(self.triple_trace)
        return LinkOutcome(links, starts, seeds, expected, failure, trace)
