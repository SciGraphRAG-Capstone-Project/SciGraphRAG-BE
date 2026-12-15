"""Q2: Qwen decomposes the question into a plan (spec 03 Q2). One LLM call, JSON mode."""

from __future__ import annotations

import json
from typing import Any

from scigraph.llm.ollama_client import OllamaClient
from scigraph.online.config import OnlineConfig, read_prompt
from scigraph.online.llm_calls import CallInfo, call_json, fill

# Spec 03 Q2.1: inserted into the system prompt and used by Q3 rule P01.
PLAN_SCHEMA: dict[str, Any] = {
    "type": "object",
    "additionalProperties": False,
    "required": ["plan_type", "steps"],
    "properties": {
        "plan_type": {"enum": ["LINEAR", "PARALLEL_COMPARE", "VERIFY", "CONVERGING"]},
        "compare_op": {"enum": ["ARGMIN", "ARGMAX", "EQUALS", None]},
        "compare_attribute": {"type": ["string", "null"]},
        "expected_entity_mention": {"type": ["string", "null"]},
        "answer_variable": {"type": ["string", "null"]},
        "steps": {
            "type": "array",
            "minItems": 1,
            "maxItems": 4,
            "items": {
                "type": "object",
                "additionalProperties": False,
                "required": [
                    "step_id",
                    "source_entity_mention",
                    "relation_text",
                    "target_variable",
                    "depends_on",
                    "answer_kind",
                    "semantic_search_text",
                ],
                "properties": {
                    "step_id": {"type": "string", "pattern": "^s[1-9]$"},
                    "branch": {"enum": ["a", "b", None]},
                    "source_entity_mention": {"type": "string", "minLength": 1},
                    "relation_text": {"type": "string", "minLength": 1},
                    "target_variable": {"type": "string", "pattern": "^\\?[a-z][a-z0-9_]*$"},
                    "depends_on": {"type": "array", "items": {"type": "string"}},
                    "answer_kind": {"enum": ["entity", "value"]},
                    "constraints": {
                        "type": "array",
                        "items": {
                            "type": "object",
                            "additionalProperties": False,
                            "required": ["type", "value"],
                            "properties": {
                                "type": {"enum": ["year", "date", "place", "number"]},
                                "value": {"type": "string"},
                            },
                        },
                    },
                    "semantic_search_text": {"type": "string", "minLength": 3},
                },
            },
        },
    },
}


class Planner:
    def __init__(self, config: OnlineConfig, client: OllamaClient) -> None:
        self.config = config
        self.client = client
        version = config.plan.prompt_version
        self.version = version
        self.repair_version = config.plan.repair_prompt_version
        self.system = fill(
            read_prompt(f"{version}.system.txt"), schema=json.dumps(PLAN_SCHEMA, indent=2)
        )
        self.user_template = read_prompt(f"{version}.user.txt")
        self.repair_template = read_prompt(f"{self.repair_version}.user.txt")
        examples = json.loads(read_prompt(f"{version}.fewshot.json"))
        self.few_shot = "\n\n".join(
            f"Question: {e['question']}\nJSON: {json.dumps(e['plan'], ensure_ascii=False)}"
            for e in examples
        )

    def user_prompt(self, question: str) -> str:
        return fill(self.user_template, few_shot_examples=self.few_shot, question=question)

    def repair_prompt(self, question: str, previous: str, errors: list[str]) -> str:
        numbered = "\n".join(f"{i}. {message}" for i, message in enumerate(errors, 1))
        return fill(
            self.repair_template,
            question=question,
            previous_json_or_raw_text=previous,
            numbered_error_messages=numbered,
        )

    def decompose(self, question_id: str, question: str) -> CallInfo:
        # max_retries 0: a JSON error is Q3 rule P01 and uses the single repair call.
        return call_json(
            self.client,
            stage="q2_plan",
            question_id=question_id,
            prompt_version=self.version,
            system=self.system,
            user=self.user_prompt(question),
            max_retries=0,
        )

    def repair(self, question_id: str, question: str, previous: str, errors: list[str]) -> CallInfo:
        return call_json(
            self.client,
            stage="q3_repair",
            question_id=question_id,
            prompt_version=self.repair_version,
            system=self.system,
            user=self.repair_prompt(question, previous, errors),
            max_retries=0,
        )
