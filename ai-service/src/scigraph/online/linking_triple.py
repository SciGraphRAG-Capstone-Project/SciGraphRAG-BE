"""Q4 of sg_triple: seeds from the endpoints of the root step's top claims (spec 04b, changed by
spec 09 F4: P1-P4).

The idea of retrieving triples first comes from HippoRAG 2. The root step's search text is the
same string as hop 1 of Q5, so ``ann_for`` hits its cache: no extra embedding. A mention is
embedded at most once (``Linker.mention_vector``). No margin abstain.

Order of decision (spec 09 F4.2): nodes whose name or alias has a key of ``mention_keys`` (P2:
only those, ranked by the claims, at most ``linking.triple_max_seeds``; P4: a second seed is exact
too) -> else one soft match through the claim endpoints (P3) -> else the by-node procedure Q4.2
as fallback.
"""

from __future__ import annotations

from typing import Any

from scigraph.online.linking import Linker, mention_keys
from scigraph.online.models import ClaimHit, SeedLink, Step, TripleSeed
from scigraph.text.normalize import is_value_surface

SEED_BRANCHES = ("exact", "soft", "fallback")  # trace key ``seed_branch`` (spec 09)


def endpoint_match(
    linker: Linker, mention: str, keys: list[str], entity_id: str
) -> tuple[str, float, dict]:
    """("exact", 1.0) when the name_key of the name or of an alias is a key of the mention;
    ("scored", s) when the soft score w_cos*cos + w_jw*jw (no w_alias, JW on the first key)
    reaches s_min; ("none", s) otherwise. The dict is for the trace."""
    cfg = linker.cfg
    info = linker.kg.entity[entity_id]
    if info.name_key in keys or any(k in info.alias_keys for k in keys):
        return "exact", 1.0, {"match": "exact"}
    if len(mention) < cfg.short_mention_len:
        return "none", 0.0, {"match": None, "reason": "short_mention"}
    q = linker.mention_vector(mention)
    cos = float(linker.vectors.cos("entity_name", q, [entity_id])[0])
    jw = linker.name_jw(keys[0], entity_id)
    score = cfg.w_cos * cos + cfg.w_jw * jw
    detail = {"cos": round(cos, 6), "jw": round(jw, 6), "score": round(score, 6)}
    if score >= cfg.s_min:
        return "scored", score, {"match": "scored", **detail}
    return "none", score, {"match": None, **detail}


def exact_nodes(linker: Linker, keys: list[str]) -> list[str]:
    """Non-value entities whose name_key or an alias key is in ``keys``, by ID (spec 09 F4.2)."""
    kg = linker.kg
    found = {
        e
        for k in keys
        for e in kg.by_name_key.get(k, []) + kg.by_alias_key.get(k, [])
        if not kg.entity[e].is_value
    }
    return sorted(found)


def _seed(entity_id: str, group: dict[str, Any]) -> TripleSeed:
    return TripleSeed(
        entity_id=entity_id,
        seed_score=group["seed_score"],
        match=group["match"],
        link_score=group["link_score"],
        claims=[
            ClaimHit(claim_id=c, cos=s)
            for c, s in sorted(group["claims"].items(), key=lambda item: (-item[1], item[0]))
        ],
    )


def link_triple(linker: Linker, mention: str, root: Step, branch: str | None) -> SeedLink:
    base: dict[str, Any] = {"mention": mention, "role": "root", "branch": branch}
    if is_value_surface(mention):
        return linker.link(mention, "root", branch)  # Q4.2 step 0, no Triple ANN
    kg = linker.kg
    keys = mention_keys(mention)
    exact = exact_nodes(linker, keys)
    text = linker.triple_ann.search_text(root, {})
    _, _, hits = linker.triple_ann.ann_for(text, root.step_id)
    match: dict[str, tuple[str, float, dict]] = {}
    groups: dict[str, dict[str, Any]] = {}
    claim_rows: list[dict[str, Any]] = []
    for cid, cos in hits:  # top ann.top_k claims, already filtered by the RAM KG
        claim = kg.claim[cid]
        ends = {}
        for e in sorted({claim.subject, claim.object}):
            if kg.entity[e].is_value:
                ends[e] = {"match": None, "reason": "value"}
                continue
            if e not in match:
                match[e] = endpoint_match(linker, mention, keys, e)
            kind, score, detail = match[e]
            ends[e] = detail
            if kind == "none":
                continue
            group = groups.setdefault(
                e, {"seed_score": cos, "match": kind, "link_score": score, "claims": {}}
            )
            group["seed_score"] = max(group["seed_score"], cos)
            group["claims"].setdefault(cid, cos)
        claim_rows.append({"claim_id": cid, "cos": round(float(cos), 6), "endpoints": ends})
    detail: dict[str, Any] = {
        "branch": branch,
        "mention": mention,
        "mention_keys": keys,
        "exact_nodes": exact,
        "search_text": text,
        "hits": [[c, round(float(s), 6)] for c, s in hits],
        "claims": claim_rows,
    }
    max_seeds = linker.cfg.triple_max_seeds
    if exact:  # P2: the KG has the name -> only those nodes; the claims only rank them
        score = {e: groups[e]["seed_score"] if e in groups else None for e in exact}
        ranked = sorted(exact, key=lambda e: (score[e] is None, -(score[e] or 0.0), e))
        kept = ranked[:max_seeds]  # P4: a second seed can only be exact
        method = "triple" if any(score[e] is not None for e in kept) else "name_exact"
        seeds = [_seed(e, groups[e]) for e in ranked if e in groups]
        cut = ranked[len(kept) :]
        decision = "exact"
    else:
        soft = sorted(
            (_seed(e, g) for e, g in groups.items() if g["match"] == "scored"),
            key=lambda g: (-g.seed_score, -g.link_score, g.entity_id),
        )
        if not soft:  # fallback: by node (name ANN | alias)
            fallback = linker.link(mention, "root", branch)
            selected = [fallback.selected] if fallback.selected else []
            detail.update(
                {
                    "seed_branch": "fallback",
                    "fallback": True,
                    "triple_seeds": [],
                    "selected_all": selected,
                }
            )
            linker.triple_trace.append(detail)
            return fallback.model_copy(update={"fallback": True, "selected_all": selected})
        kept = [soft[0].entity_id]  # P3, P4: one soft seed
        method, seeds, cut, decision = "triple", soft, [g.entity_id for g in soft[1:]], "soft"
    detail.update(
        {
            "seed_branch": decision,
            "fallback": False,
            "triple_seeds": [g.model_dump(mode="json") for g in seeds],
            "selected_all": kept,
            "cut_by_max_seeds": cut,
        }
    )
    linker.triple_trace.append(detail)
    return SeedLink(**base, method=method, selected=kept[0], selected_all=kept, triple_seeds=seeds)


def triple_seed_function(linker: Linker):
    """The sg_triple seed function for ``Linker.link_all``."""

    def seed(mention: str, root: Step, branch: str | None) -> SeedLink:
        return link_triple(linker, mention, root, branch)

    return seed
