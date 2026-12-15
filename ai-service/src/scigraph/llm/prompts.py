"""Load versioned prompt files and fill their placeholders."""

from __future__ import annotations

import re
from dataclasses import dataclass
from pathlib import Path

from scigraph.config import resolve_resource
from scigraph.ids import sha256_text

_PLACEHOLDER = re.compile(r"\{(context_block|chunk_text|mentions_json|candidates_json)\}")


@dataclass(frozen=True)
class Prompt:
    version: str
    system: str
    user_template: str

    @property
    def hashes(self) -> dict[str, str]:
        return {
            f"{self.version}.system.txt": sha256_text(self.system),
            f"{self.version}.user.txt": sha256_text(self.user_template),
        }


def load_prompt(version: str, prompts_dir: str | Path = "prompts") -> Prompt:
    directory = resolve_resource(prompts_dir)
    system = (directory / f"{version}.system.txt").read_text(encoding="utf-8")
    user = (directory / f"{version}.user.txt").read_text(encoding="utf-8")
    return Prompt(version=version, system=system.strip("\n"), user_template=user.strip("\n"))


def render_user(
    template: str,
    *,
    chunk_text: str,
    mentions_json: str = "",
    candidates_json: str = "{}",
) -> str:
    """Single-pass placeholder substitution.

    ``chunk_text`` is the exact chunk text (K3, K4: no tags). There is no page-title placeholder.
    ``candidates_json`` holds the earlier names a1, a2, ... of K4.1.

    The prompt files still start with a ``{context_block}`` line from the removed C2 (D-K2-5). It is
    always dropped, so the rendered prompt (and the LLM cache key) is the same as before."""
    template = template.replace("{context_block}\n\n", "")
    values = {
        "context_block": "",
        "chunk_text": chunk_text,
        "mentions_json": mentions_json,
        "candidates_json": candidates_json,
    }
    return _PLACEHOLDER.sub(lambda m: values[m.group(1)], template)
