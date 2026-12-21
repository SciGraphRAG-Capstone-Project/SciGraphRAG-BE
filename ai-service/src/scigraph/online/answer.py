"""Q8.6-Q8.9: answer prompt (passages + paths), the Qwen call and post-processing (spec 06,
changed by spec 06b: passages, partial paths, seed passages, prompt ``answer.prompt_version``).

Both prompt files are filled with the same values. ``q8_answer_v4`` (spec 06b section 9, default)
puts the instructions and the context in the system message and only the question in the user
message, as the ``rag_response`` prompt of PathRAG; v2 / v3 (fixed system line, context in the user
message) are kept for older runs.

``q8_answer_v5`` (M30, docs/DECISIONS.md D-M30-1) = v4 plus an ``---Answer options---`` block before
the passages, only for closed questions: two options for a PARALLEL_COMPARE choice (ARGMIN /
ARGMAX), "yes or no" for VERIFY or EQUALS. Every other question is sent with the v4 files and the
label ``q8_answer_v4``, byte for byte, so it hits the v4 Q8 cache. An "unknown" reply is kept.

The model is always called, also when an earlier step failed, so every question has one answer
call and the EM/F1 denominator is the full question list. Shared by sg_node and sg_triple.
"""

from __future__ import annotations

import re
from dataclasses import dataclass
from typing import Any

from scigraph.llm.ollama_client import OllamaClient
from scigraph.online.config import OnlineConfig, read_prompt
from scigraph.online.kg_memory import KGMemory
from scigraph.online.llm_calls import CallInfo, call_text, fill
from scigraph.online.models import PassageSelection, Plan, ScoredPath
from scigraph.online.render import NO_PATHS, Renderer, render_passages, seed_lines

# options prompt -> the prompt sent unchanged when a question gets no options block (M30)
OPTIONS_BASE = {"q8_answer_v5": "q8_answer_v4"}
YES_NO_OPTIONS = "Reply yes or no. Do not reply unknown."
_PREFIX = re.compile(r"^\s*answer\s*:\s*", re.IGNORECASE)
_QUOTES = {'"': '"', "'": "'", "“": "”", "‘": "’", "`": "`"}


def postprocess(raw: str | None) -> str:
    """Q8.7: first non-empty line; drop "Answer:", outer quotes, outer spaces and one final dot;
    yes / no / unknown in lower case. Also applied to the answers of original PathRAG."""
    lines = [line for line in (raw or "").splitlines() if line.strip()]
    if not lines:
        return "unknown"
    s = _PREFIX.sub("", lines[0]).strip()
    if len(s) >= 2 and s[0] in _QUOTES and s[-1] == _QUOTES[s[0]]:
        s = s[1:-1].strip()
    if s.endswith("."):
        s = s[:-1].strip()
    if s.lower() in {"yes", "no", "unknown"}:
        s = s.lower()
    return s or "unknown"


def postprocess_long(raw: str | None) -> str:
    """Preserve a sourced product answer; keep the research benchmark parser unchanged."""
    answer = _PREFIX.sub("", (raw or "").strip()).strip()
    return answer if answer and answer.casefold() != "unknown" else "unknown"


_SHORT_FORMAT = (
    "Reply with the shortest possible answer (an entity name, date, or number). "
    "For yes/no questions reply exactly: yes or no. If the source passages and "
    "knowledge paths are not sufficient, reply exactly: unknown"
)
_PRODUCT_FORMAT = (
    "For open questions, explain the answer in 2-5 clear sentences in the user's language. "
    "For yes/no and fixed-choice questions, follow the answer options exactly. "
    "Use only supplied source passages and knowledge paths; distinguish graph labels "
    "from what the passages actually establish. If evidence is insufficient, reply exactly: unknown."
)


def product_answer_prompt(template: str, enabled: bool) -> str:
    if not enabled:
        return template
    if _SHORT_FORMAT not in template:
        raise ValueError("Q8 prompt does not contain the expected answer format")
    return template.replace(_SHORT_FORMAT, _PRODUCT_FORMAT)


def answer_options(plan: Plan | None) -> str | None:
    """M30: the ---Answer options--- text of a closed question, None for any other plan.

    VERIFY, or any plan with compare_op EQUALS (the planner gives the yes/no questions of 2Wiki
    as PARALLEL_COMPARE + EQUALS), asks for yes or no. PARALLEL_COMPARE with ARGMIN / ARGMAX
    offers the source_entity_mention of the first step of branch a and of branch b, as the
    planner copied them from the question."""
    if plan is None:
        return None
    if plan.plan_type == "VERIFY" or plan.compare_op == "EQUALS":
        return YES_NO_OPTIONS
    if plan.plan_type != "PARALLEL_COMPARE":
        return None
    chains = plan.chains()
    if not chains.get("a") or not chains.get("b"):
        return None
    a, b = chains["a"][0].source_entity_mention, chains["b"][0].source_entity_mention
    return (
        f"The question asks to choose between: {a} and {b}.\n"
        "Reply with exactly one of them. Do not reply unknown."
    )


@dataclass
class AnswerOutcome:
    answer: str
    call: CallInfo
    paths_text: str
    passages_text: str
    printed_path_ids: list[str]
    passages: PassageSelection
    context_overflow: bool
    failure_code: str | None
    options: str | None = None

    def trace(self, graph_answer: str | None) -> dict[str, Any]:
        return {
            "prompt": {"system": self.call.system, "user": self.call.user},  # spec 06b 9.4
            **self.call.trace(),
            "answer": self.answer,
            "graph_answer": graph_answer,
            "printed_path_ids": self.printed_path_ids,
            "passages_selected": self.passages.selected,
            "passages_skipped": self.passages.skipped,
            "passage_chars_total": self.passages.chars_total,
            "seed_passages": self.passages.seed_labels,
            "context_overflow": self.context_overflow,
            "answer_options": self.options,
        }


class Answerer:
    def __init__(
        self, config: OnlineConfig, client: OllamaClient, renderer: Renderer, kg: KGMemory
    ) -> None:
        self.config = config
        self.client = client
        self.renderer = renderer
        self.kg = kg
        self.version = config.answer.prompt_version
        self.base_version = OPTIONS_BASE.get(self.version, self.version)
        self.system_template = read_prompt(f"{self.base_version}.system.txt")
        self.user_template = read_prompt(f"{self.base_version}.user.txt")
        self.options_templates: tuple[str, str] | None = None
        if self.version in OPTIONS_BASE:
            self.options_templates = (
                read_prompt(f"{self.version}.system.txt"),
                read_prompt(f"{self.version}.user.txt"),
            )

    def blocks(
        self,
        top: list[ScoredPath],
        passages: PassageSelection,
        computed_text: list[str],
        plan: Plan | None = None,
    ) -> tuple[str, str, list[str]]:
        """({paths}, {passages}, printed path ids). The "No path found from ..." lines of seed
        passages close the path block, before the "Computed ..." lines (spec 06b 4.4)."""
        text, printed = self.renderer.render(top, passages, plan)
        lines = seed_lines(self.kg, passages)
        if lines:
            text = "\n\n".join(part for part in (text, "\n".join(lines)) if part)
        if not text:
            return NO_PATHS, render_passages(self.kg, passages), printed
        if computed_text:
            text = f"{text}\n\n" + "\n".join(computed_text)
        return text, render_passages(self.kg, passages), printed

    def generate_answer(
        self,
        question_id: str,
        question: str,
        top: list[ScoredPath],
        passages: PassageSelection,
        computed_text: list[str],
        plan: Plan | None = None,
    ) -> AnswerOutcome:
        paths_text, passages_text, printed = self.blocks(top, passages, computed_text, plan)
        values = {"question": question, "passages": passages_text, "paths": paths_text}
        options = answer_options(plan) if self.options_templates is not None else None
        version, (system_t, user_t) = self.base_version, (self.system_template, self.user_template)
        if options is not None and self.options_templates is not None:
            version, (system_t, user_t) = self.version, self.options_templates
            values["options"] = options
        call = call_text(
            self.client,
            stage="q8_answer",
            question_id=question_id,
            prompt_version=version,
            system=product_answer_prompt(fill(system_t, **values), self.config.answer.product_long_form),
            user=fill(user_t, **values),
        )
        limit = self.config.llm.num_ctx - self.config.answer.overflow_margin_tokens
        overflow = any(int(row.get("prompt_eval_count") or 0) >= limit for row in call.logs)
        args = (paths_text, passages_text, printed, passages, overflow)
        if not call.ok:
            return AnswerOutcome("unknown", call, *args, "LLM_ERROR", options)
        parser = postprocess_long if self.config.answer.product_long_form else postprocess
        return AnswerOutcome(parser(call.raw_output), call, *args, None, options)
