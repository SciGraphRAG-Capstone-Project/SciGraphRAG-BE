"""K6: assemble Claims (predicate_key, merge duplicates by (subject, predicate_key, object))."""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Protocol

from scigraph import ids
from scigraph.models import Claim, ErrorRecord, RawRelation
from scigraph.text.lemma import Lemmatizer

STAGE = "k6_claims"
NEG_KEEP = frozenset({"not", "never", "no"})
DROP_EDGE = frozenset({"be", "a", "an", "the", "have", "do"})


def key_from_lemmas(pairs: list[tuple[str, str]]) -> str:
    """K6.2 on (lower-cased token, lemma) pairs: n't -> not, trim DROP_EDGE at both ends."""
    tokens = ["not" if token == "n't" else lemma for token, lemma in pairs]
    start, end = 0, len(tokens)
    while start < end and tokens[start] in DROP_EDGE and tokens[start] not in NEG_KEEP:
        start += 1
    while end > start and tokens[end - 1] in DROP_EDGE and tokens[end - 1] not in NEG_KEEP:
        end -= 1
    kept = tokens[start:end] or tokens  # D-K7-4: never return an empty key
    return " ".join(kept)


def predicate_key(relation_text: str, lemmatizer: Lemmatizer) -> str:
    return key_from_lemmas(lemmatizer.lemmas(relation_text))


def is_negated(key: str) -> bool:
    """True when predicate_key holds not / never / no (such claims stay out of profiles)."""
    return bool(NEG_KEEP & set(key.split()))


class KeySource(Protocol):
    """Where K6 gets predicate_key: computed in-process, or read from the spaCy container's file."""

    def key(self, relation_text: str) -> str: ...


class LemmatizerKeys:
    """predicate_key computed in-process with a lemmatizer (also what the container runs)."""

    def __init__(self, lemmatizer: Lemmatizer) -> None:
        self.lemmatizer = lemmatizer

    def key(self, relation_text: str) -> str:
        return predicate_key(relation_text, self.lemmatizer)


@dataclass
class ClaimResult:
    claims: list[Claim]
    errors: list[ErrorRecord] = field(default_factory=list)


def _unique(values: list[str]) -> list[str]:
    return list(dict.fromkeys(values))


def assemble_claims(
    relations: list[RawRelation],
    mention_entity: dict[str, str],
    keys: KeySource,
) -> ClaimResult:
    errors: list[ErrorRecord] = []
    groups: dict[tuple[str, str, str], list[RawRelation]] = {}
    for relation in relations:
        subject = mention_entity.get(relation.subject_mention_id)
        obj = mention_entity.get(relation.object_mention_id)
        if subject is None or obj is None:
            errors.append(
                ErrorRecord(
                    stage=STAGE,
                    code="MISSING_ENTITY",
                    message="endpoint has no entity",
                    chunk_id=relation.chunk_id,
                    ref_id=relation.raw_relation_key,
                )
            )
            continue
        if subject == obj:
            errors.append(
                ErrorRecord(
                    stage=STAGE,
                    code="SELF_LOOP_AFTER_MERGE",
                    message="both endpoints resolved to one entity",
                    chunk_id=relation.chunk_id,
                    ref_id=relation.raw_relation_key,
                )
            )
            continue
        groups.setdefault((subject, keys.key(relation.relation_text), obj), []).append(relation)
    claims: list[Claim] = []
    for (subject, key, obj), members in groups.items():
        predicates = _unique([r.relation_text for r in members])
        pronouns = [p for r in members for p in (r.subject_pronoun, r.object_pronoun) if p]
        claims.append(
            Claim(
                claim_id=ids.claim_id(subject, key, obj),
                subject_entity_id=subject,
                object_entity_id=obj,
                predicate=predicates[0],
                predicates=predicates,
                predicate_key=key,
                evidence_ids=_unique([r.evidence_id for r in members]),
                raw_relation_keys=[r.raw_relation_key for r in members],
                chunk_ids=_unique([r.chunk_id for r in members]),
                llm_quotes=_unique([r.llm_quote for r in members]),
                resolved_from=_unique(pronouns),
            )
        )
    return ClaimResult(claims=claims, errors=errors)
