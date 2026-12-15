"""Per-question metrics (spec 08 section 3). Only ``eval/`` reads the gold file.

Names are compared with ``norm()`` of ``eval/normalize.py`` (accents, case, punctuation and
articles removed); values also by the Offline ``normalize_value``. Runs of original PathRAG have
no SciGraph paths: AIC, AIP, seed recall, chain recall and the passage recalls are None. AIC-text,
grounded EM and EM outside the context (spec 06b 9.5) apply to all three configurations.
"""

from __future__ import annotations

import unicodedata
from collections import Counter
from typing import Any

from scigraph.eval.normalize import gold_answers, norm
from scigraph.online.kg_memory import KGMemory, strip_paren
from scigraph.online.plan_check import q3_record
from scigraph.online.render import chunk_text_for_prompt, passage_text
from scigraph.text.normalize import (
    FULL_DATE_PATTERNS,
    MONTH_YEAR_PATTERN,
    NUMBER_PATTERN,
    YEAR_PATTERN,
    is_value_surface,
    normalize_value,
)

COMPARISON_TYPES = {
    "2wiki": {"comparison", "bridge_comparison"},
    "hotpotqa": {"comparison"},
}


# --- EM / F1 --------------------------------------------------------------------------------------
def exact_match(pred: str | None, golds: list[str]) -> int:
    if pred is None or pred.strip().lower() == "unknown":
        return 0
    p = norm(pred)
    return int(any(p == norm(g) for g in golds))


def f1_score(pred: str | None, golds: list[str]) -> float:
    if pred is None or pred.strip().lower() == "unknown":
        return 0.0
    tokens = norm(pred).split()
    best = 0.0
    for g in golds:
        gold_tokens = norm(g).split()
        common = Counter(tokens) & Counter(gold_tokens)
        same = sum(common.values())
        if same == 0:
            continue
        precision, recall = same / len(tokens), same / len(gold_tokens)
        best = max(best, 2 * precision * recall / (precision + recall))
    return best


# --- name matching --------------------------------------------------------------------------------
def node_matches(kg: KGMemory, entity_id: str, text: str) -> bool:
    """norm(canonical name or an alias) == norm(text), or a value entity with the same
    normalized value."""
    info = kg.entity.get(entity_id)
    if info is None:
        return False
    key = norm(text)
    if key and any(norm(n) == key for n in (info.canonical_name, *info.aliases)):
        return True
    return bool(info.is_value and info.normalized_value == normalize_value(text))


def is_comparison(gold: dict[str, Any]) -> bool:
    return gold.get("question_type") in COMPARISON_TYPES.get(gold.get("dataset", ""), set())


def aic_applies(gold: dict[str, Any]) -> bool:
    """AIC and AIP: not yes/no, not a comparison question."""
    return not gold.get("is_yes_no") and not is_comparison(gold)


def answer_in_context(kg: KGMemory, printed: list[dict[str, Any]], golds: list[str]) -> int:
    nodes = {n for p in printed for n in p["nodes"]}  # synonym nodes are path nodes too
    return int(any(node_matches(kg, n, g) for n in sorted(nodes) for g in golds))


def _values_in(text: str) -> set[str]:
    found: set[str] = set()
    for pattern in (*FULL_DATE_PATTERNS, MONTH_YEAR_PATTERN, YEAR_PATTERN):
        found.update(normalize_value(m.group(0)) for m in pattern.finditer(text))
    for token in text.replace(",", "").split():
        token = token.strip(".;:()[]")
        if token and NUMBER_PATTERN.fullmatch(token):
            found.add(normalize_value(token))
    return found


def answer_in_passages(kg: KGMemory, chunk_ids: list[str], golds: list[str]) -> int:
    """AIP of runs before spec 06b: the printed chunk texts."""
    return answer_in_texts(
        [chunk_text_for_prompt(kg, c) for c in chunk_ids if c in kg.chunk], golds
    )


def printed_passage_texts(
    kg: KGMemory, passages: list[dict[str, Any]], max_chars: int
) -> list[str]:
    """passage_text of every printed passage (spec 06b 7), in label order."""
    return [
        passage_text(kg, row["source_id"], row["chunk_ids"], max_chars)
        for row in passages
        if row["source_id"] in kg.source and all(c in kg.chunk for c in row["chunk_ids"])
    ]


def answer_in_texts(texts: list[str], golds: list[str]) -> int:
    """Gold answer between word boundaries in the printed texts (or, for a date, year or number,
    the same normalized value among the values written in them)."""
    if not texts:
        return 0
    joined = " ".join(texts)
    padded = f" {norm(joined)} "
    values: set[str] | None = None
    for g in golds:
        key = norm(g)
        if key and f" {key} " in padded:
            return 1
        if is_value_surface(g):
            values = _values_in(joined) if values is None else values
            if normalize_value(g) in values:
                return 1
    return 0


# --- AIC-text (spec 06b 9.5) ------------------------------------------------------------------
V4_PASSAGES, V4_PATHS = "---Source passages---", "---Knowledge paths---"  # q8_answer_v4 system
V3_PASSAGES, V3_PATHS = "\nSource passages:\n", "\n\nKnowledge paths:\n"  # q8_answer_v2/v3 user
V6_FACTS = "---Related facts---"  # q8_answer_v6 system (spec 10, Q8b)


def prompt_context(trace: dict[str, Any]) -> str:
    """The whole context given to the answer LLM. PathRAG: ``answer_prompt_context`` of the trace
    (``run_pathrag_A.py``; ``pathrag_context`` of ``pathrag-original-run``). SciGraph: the filled
    ``{passages}`` and ``{paths}`` blocks, cut out of the system message (v4) or the user message
    (v2 / v3), without the section headings. "" when the trace has no answer prompt. When Q8b ran
    (spec 10), the context of the Q8b prompt, which gave the final answer: passages, paths and
    related facts."""
    for key in ("answer_prompt_context", "pathrag_context"):
        if trace.get(key):
            return str(trace[key])
    q8b_prompt = (trace.get("q8b") or {}).get("prompt")
    if isinstance(q8b_prompt, dict) and V4_PASSAGES in str(q8b_prompt.get("system") or ""):
        context = str(q8b_prompt["system"]).split(V4_PASSAGES, 1)[1]
        return context.replace(V4_PATHS, "\n").replace(V6_FACTS, "\n")
    answer = trace.get("answer") or {}
    prompt = answer.get("prompt")
    if isinstance(prompt, dict):  # since M25: {"system": ..., "user": ...}
        system, user = str(prompt.get("system") or ""), str(prompt.get("user") or "")
    else:  # traces before M25: the user message, the system message apart
        system, user = str(answer.get("system") or ""), str(prompt or "")
    if V4_PASSAGES in system:
        return system.split(V4_PASSAGES, 1)[1].replace(V4_PATHS, "\n")
    if V3_PASSAGES in user:
        context = user.split(V3_PASSAGES, 1)[1].rstrip()
        context = context.removesuffix("Answer:")
        return context.replace(V3_PATHS, "\n\n")
    return ""


def positions(path: dict[str, Any]) -> list[set[str]]:
    """Nodes of a printed path by step; a synonym hop joins its node to the current step."""
    steps = [{path["nodes"][0]}] if path["nodes"] else []
    for kind, _, to in path.get("hops", []):
        if kind == "synonym":
            steps[-1].add(to)
        else:
            steps.append({to})
    return steps


def gold_roots(evidences: list[list[str]]) -> list[frozenset[str]]:
    """Subjects of gold triples that are not the object of another gold triple, each as the key
    set {norm(r), norm(strip_paren(r))} (spec 09 F5: "Boogeyman (film)" also matches a node
    "Boogeyman"). Roots with the same key set count once."""
    objects = {norm(o) for _, _, o in evidences}
    roots: list[frozenset[str]] = []
    for s, _, _ in evidences:
        if norm(s) in objects:
            continue
        keys = frozenset(k for k in (norm(s), norm(strip_paren(s))) if k)
        if keys and keys not in roots:
            roots.append(keys)
    return roots


def seed_matches_root(kg: KGMemory, entity_id: str, root: frozenset[str]) -> bool:
    """norm of the seed's canonical name or of an alias is a key of the gold root (spec 09 F5)."""
    info = kg.entity.get(entity_id)
    if info is None:
        return False
    return any(norm(n) in root for n in (info.canonical_name, *info.aliases))


def seed_recall(kg: KGMemory, seeds: list[str], evidences: list[list[str]]) -> float | None:
    roots = gold_roots(evidences)
    if not roots:
        return None
    hit = sum(1 for r in roots if any(seed_matches_root(kg, s, r) for s in seeds))
    return hit / len(roots)


def wrong_seed_rate(
    kg: KGMemory, root_links: list[dict[str, Any]], evidences: list[list[str]]
) -> float | None:
    """Share of root steps that have seeds of which none matches a gold root."""
    roots = gold_roots(evidences)
    seeded = [link for link in root_links if link.get("selected_all")]
    if not roots or not seeded:
        return None
    wrong = sum(
        1
        for link in seeded
        if not any(seed_matches_root(kg, s, r) for s in link["selected_all"] for r in roots)
    )
    return wrong / len(seeded)


def chain_recall(
    kg: KGMemory, printed: list[dict[str, Any]], evidences: list[list[str]]
) -> float | None:
    if not evidences:
        return None
    pairs = []
    for p in printed:
        steps = positions(p)
        pairs += list(zip(steps, steps[1:], strict=False))

    def linked(s: str, o: str) -> bool:
        for left, right in pairs:
            if (
                any(node_matches(kg, n, s) for n in left)
                and any(node_matches(kg, n, o) for n in right)
            ) or (
                any(node_matches(kg, n, o) for n in left)
                and any(node_matches(kg, n, s) for n in right)
            ):
                return True
        return False

    return sum(1 for s, _, o in evidences if linked(s, o)) / len(evidences)


def _title(text: str) -> str:
    return unicodedata.normalize("NFC", str(text)).strip()


def passage_recall(
    kg: KGMemory, printed: list[dict[str, Any]], supporting_facts: list[Any]
) -> float | None:
    """Recall@K passage: supporting titles with an evidence sentence of a top-K claim."""
    titles = {_title(f[0]) for f in supporting_facts if f}
    if not titles:
        return None
    found = set()
    for p in printed:
        for cid in p.get("claim_ids", []):
            claim = kg.claim.get(cid)
            if claim is None:
                continue
            for evidence_id in claim.evidence_ids:
                evidence = kg.evidence.get(evidence_id)
                if evidence is not None:
                    found.add(_title(kg.source_title(evidence.source_id)))
    return len(titles & found) / len(titles)


def chunk_recall(
    kg: KGMemory,
    chunk_ids: list[str],
    supporting_facts: list[Any],
    passages: list[dict[str, Any]] | None = None,
) -> float | None:
    """Supporting titles with at least one printed passage (spec 06b 7; runs before it: printed
    chunk) of a Source with that title."""
    titles = {_title(f[0]) for f in supporting_facts if f}
    if not titles:
        return None
    if passages is not None:
        sources = [row["source_id"] for row in passages]
    else:
        sources = [kg.chunk[c].source_id for c in chunk_ids if c in kg.chunk]
    found = {_title(kg.source_title(s)) for s in sources}
    return len(titles & found) / len(titles)


# --- plan type ------------------------------------------------------------------------------------
def accepted_plan_types(gold: dict[str, Any]) -> set[str] | None:
    """Spec 08 section 3.1; None = no mapping (not scored)."""
    dataset, qtype, yes_no = gold.get("dataset"), gold.get("question_type"), gold.get("is_yes_no")
    if dataset == "2wiki":
        if qtype in ("compositional", "inference"):
            return {"LINEAR"}
        if qtype in ("comparison", "bridge_comparison"):
            return {"PARALLEL_COMPARE", "VERIFY"} if yes_no else {"PARALLEL_COMPARE"}
    if dataset == "hotpotqa":
        if qtype == "bridge":
            return {"VERIFY"} if yes_no else {"LINEAR"}
        if qtype == "comparison":
            return {"PARALLEL_COMPARE", "VERIFY"} if yes_no else {"PARALLEL_COMPARE"}
    if dataset == "musique" and qtype in ("2hop", "3hop1", "4hop1"):
        return {"LINEAR"}
    return None


def plan_type_ok(result: dict[str, Any], gold: dict[str, Any]) -> int | None:
    accepted = accepted_plan_types(gold)
    if accepted is None:
        return None
    plan_type = result.get("plan_type")
    if plan_type not in accepted:
        return 0
    # yes/no comparison: PARALLEL_COMPARE is accepted only with EQUALS
    if plan_type == "PARALLEL_COMPARE" and gold.get("is_yes_no"):
        computed = result.get("computed") or {}
        return int(computed.get("op") == "EQUALS") if computed else None
    return 1


def normalize_gold(row: dict[str, Any]) -> dict[str, Any]:
    """Gold lines written before M12 have record_id / type and no is_yes_no (D-M12-1)."""
    gold = dict(row)
    gold.setdefault("question_id", gold.get("record_id"))
    if gold.get("question_type") is None and gold.get("type") is not None:
        gold["question_type"] = gold["type"]
    if "is_yes_no" not in gold:
        gold["is_yes_no"] = str(gold.get("answer") or "").strip().lower() in {"yes", "no"}
    gold.setdefault("answer_aliases", [])
    gold.setdefault("evidences", [])
    gold.setdefault("supporting_facts", [])
    return gold


# --- trace readers --------------------------------------------------------------------------------
def root_links(trace: dict[str, Any]) -> list[dict[str, Any]]:
    linking = trace.get("seed_linking") or {}
    links = linking.get("links", []) if isinstance(linking, dict) else linking  # old runs: list
    out = []
    for link in links:
        if link.get("role") != "root":
            continue
        if "selected_all" not in link:  # runs before 23/11/2026
            link = {**link, "selected_all": [link["selected"]] if link.get("selected") else []}
        out.append(link)
    return out


def seeds_of(trace: dict[str, Any]) -> list[str]:
    return [s for link in root_links(trace) for s in link.get("selected_all") or []]


def is_graph_run(result: dict[str, Any]) -> bool:
    """False for original PathRAG (variant "pathrag", or graph_metrics=false of older runs)."""
    return result.get("variant") != "pathrag" and result.get("graph_metrics", True)


def question_metrics(
    kg: KGMemory,
    result: dict[str, Any],
    trace: dict[str, Any],
    gold: dict[str, Any],
    passage_max_chars: int = 2000,
) -> dict[str, Any]:
    """``passage_max_chars`` = ``answer.passage_max_chars`` of the run (rebuilds passage texts)."""
    golds = gold_answers(gold)
    answer = trace.get("answer") or {}
    printed = answer.get("printed_paths") or []
    chunk_ids = result.get("chunk_ids") or []
    passages = result.get("passages")  # None: run before spec 06b
    if passages is not None:
        texts = printed_passage_texts(kg, passages, passage_max_chars)
    else:
        texts = [chunk_text_for_prompt(kg, c) for c in chunk_ids if c in kg.chunk]
    two_wiki = gold.get("dataset") == "2wiki"
    em = exact_match(result.get("qwen_answer"), golds)
    context = prompt_context(trace)
    aic_text = answer_in_texts([context] if context else [], golds) if aic_applies(gold) else None
    graph = is_graph_run(result)
    roots = root_links(trace) if graph else []
    evidences = gold.get("evidences") or []
    facts = gold.get("supporting_facts") or []
    q3 = q3_record(trace.get("plan_audit")) if graph else None
    scored_seeds = sum(
        1
        for link in roots
        for seed in link.get("triple_seeds") or []
        if seed.get("entity_id") in (link.get("selected_all") or []) and seed["match"] == "scored"
    )
    return {
        "question_id": result["question_id"],
        "question_type": gold.get("question_type"),
        "dataset": gold.get("dataset"),
        "is_yes_no": bool(gold.get("is_yes_no")),
        "variant": result.get("variant"),
        "pred": result.get("qwen_answer"),
        "gold": gold.get("answer"),
        "em": em,
        "f1": f1_score(result.get("qwen_answer"), golds),
        "unknown": int((result.get("qwen_answer") or "").strip().lower() == "unknown"),
        "aic": answer_in_context(kg, printed, golds) if graph and aic_applies(gold) else None,
        "aip": answer_in_texts(texts, golds) if graph and aic_applies(gold) else None,
        "aic_text": aic_text,  # every configuration, PathRAG too (spec 06b 9.5)
        "em_grounded": None if aic_text is None else int(em == 1 and aic_text == 1),
        "em_outside": None if aic_text is None else int(em == 1 and aic_text == 0),
        "n_chunks": len(chunk_ids) if graph else None,
        "chunk_chars": answer.get("passage_chars_total", answer.get("chunk_chars_total"))
        if graph
        else None,
        "context_kind": result.get("context_kind") if graph else None,
        "n_passages": len(passages) if graph and passages is not None else None,
        "n_entity_passages": sum(1 for row in passages if row.get("kind") == "entity")
        if graph and passages is not None
        else None,  # spec 09 F7
        "passage_kinds": dict(Counter(str(row.get("kind")) for row in passages))
        if graph and passages is not None
        else None,
        "passage_chars": answer.get("passage_chars_total") if graph else None,
        "n_partial_paths": sum(1 for p in result.get("top_paths") or [] if p.get("partial"))
        if graph and passages is not None
        else None,
        "seed_recall": seed_recall(kg, seeds_of(trace), evidences) if graph and two_wiki else None,
        "wrong_seed": wrong_seed_rate(kg, roots, evidences) if graph and two_wiki else None,
        "chain_recall": chain_recall(kg, printed, evidences) if graph and two_wiki else None,
        "passage_recall": passage_recall(kg, printed, facts) if graph else None,
        "chunk_recall": chunk_recall(kg, chunk_ids, facts, passages) if graph else None,
        "plan_type": result.get("plan_type"),
        "plan_type_ok": plan_type_ok(result, gold) if graph else None,
        "n_steps": q3["n_steps"] if q3 else None,  # steps of the accepted plan
        "repaired": int(q3["repaired"]) if q3 else None,
        "multi_entity_suspect": int(q3["multi_entity_suspect"]) if q3 else None,
        "q3": q3,
        "verify_status": (result.get("computed") or {}).get("status")
        if result.get("plan_type") == "VERIFY"
        else None,
        "failure_code": result.get("failure_code"),
        "graph_answer": result.get("graph_answer"),
        "qwen_differs_from_code": int(
            norm(result.get("graph_answer")) != norm(result.get("qwen_answer"))
        )
        if graph and result.get("graph_answer") is not None
        else None,
        "n_seeds": max((len(link.get("selected_all") or []) for link in roots), default=0)
        if graph
        else None,
        "fallback": int(any(link.get("fallback") for link in roots)) if graph else None,
        "scored_seeds": scored_seeds if graph else None,
        "close_multi_seed": (trace.get("scoring") or {}).get("close_multi_seed"),
        "context_overflow": int(bool(answer.get("context_overflow"))) if graph else None,
        **q8b_metrics(result, trace, golds, graph),
    }


def q8b_metrics(
    result: dict[str, Any], trace: dict[str, Any], golds: list[str], graph: bool
) -> dict[str, Any]:
    """Spec 10 section 10: the Q8 answer before Q8b (= the final answer when Q8b did not run), its
    EM / F1 / unknown, closed question (Q8 had an answer options block) and the Q8b tokens."""
    used = bool(result.get("q8b_used"))
    first = result.get("q8_answer_first") if used else result.get("qwen_answer")
    q8b = trace.get("q8b") or {}
    return {
        "q8b_used": int(used) if graph else None,
        "q8_answer_first": first,
        "em_first": exact_match(first, golds),
        "f1_first": f1_score(first, golds),
        "unknown_first": int((first or "").strip().lower() == "unknown"),
        "closed": int((trace.get("answer") or {}).get("answer_options") is not None)
        if graph
        else None,
        "q8b_error": result.get("q8b_error"),
        "q8b_prompt_tokens": q8b.get("prompt_tokens") if used else None,
        "q8b_output_tokens": q8b.get("output_tokens") if used else None,
        "q8b_passages_added": len(q8b.get("passages_added") or []) if used else None,
    }
