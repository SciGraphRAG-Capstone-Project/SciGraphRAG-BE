"""Run SciGraph's own predicate-key program in an isolated spaCy environment."""

from __future__ import annotations

import os
import subprocess
from pathlib import Path
from typing import Any

from scigraph.predicate_keys import PredicateKeyError


class IsolatedSpacyKeyRunner:
    def __init__(self, python: Path, model: str = "en_core_web_sm") -> None:
        self.python = python
        self.model = model

    def _call(self, args: list[str]) -> str:
        if not self.python.is_file():
            raise PredicateKeyError(f"isolated spaCy interpreter is missing: {self.python}")
        environment = dict(os.environ)
        environment["PYTHONPATH"] = str(Path(__file__).resolve().parents[3])
        result = subprocess.run(
            [str(self.python), *args],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            env=environment,
            check=False,
        )
        if result.returncode:
            raise PredicateKeyError(
                f"isolated spaCy failed (exit {result.returncode}): {result.stderr[-500:]}"
            )
        return result.stdout.strip()

    def prepare(self) -> dict[str, Any]:
        versions = self._call(
            [
                "-c",
                "import importlib.metadata as m, spacy, sys; "
                "print(spacy.__version__, m.version(sys.argv[1]))",
                self.model,
            ]
        ).split()
        if len(versions) != 2:
            raise PredicateKeyError("isolated spaCy version probe returned invalid output")
        return {
            "name": "spacy_docker",
            "spacy_version": versions[0],
            "spacy_model": self.model,
            "spacy_model_version": versions[1],
            "isolated_python": str(self.python),
        }

    def run(self, texts_path: Path, out_path: Path) -> None:
        self._call(
            [
                "-m",
                "scigraph.predicate_keys",
                "--texts",
                str(texts_path),
                "--out",
                str(out_path),
                "--model",
                self.model,
            ]
        )
