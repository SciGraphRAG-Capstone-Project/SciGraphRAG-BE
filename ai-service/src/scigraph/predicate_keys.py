"""K7 predicate keys from spaCy in a Linux Docker container (docs/DECISIONS.md D-ENV-1).

Windows Smart App Control blocks spaCy's compiled modules on the development machine. So spaCy
does not run in the build process: after K5 the build writes every distinct relation_text to
``relation_texts.txt``; a Linux container (``docker/spacy/Dockerfile``) runs this module with
spaCy + en_core_web_sm and the repository's own ``claims.predicate_key`` rules, and writes
``predicate_keys.json``. K7 only reads that file and stops when a relation_text is missing, so no
claim gets a key computed some other way.

This module is also the container entry point (``python -m scigraph.predicate_keys``): it imports
nothing heavier than pydantic and PyYAML.
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
from collections.abc import Iterable
from pathlib import Path
from typing import Any, Protocol

from scigraph.claims import LemmatizerKeys
from scigraph.ids import canonical_json, sha256_bytes
from scigraph.io.atomic import write_text_atomic
from scigraph.text.lemma import Lemmatizer

TEXTS_FILE = "relation_texts.txt"
KEYS_FILE = "predicate_keys.json"
FORMAT = "scigraph-predicate-keys-v2"
DOCKERFILE_DIR = "docker/spacy"
SRC_DIR = Path(__file__).resolve().parents[1]  # the directory that holds the scigraph package
CONTAINER_WORK = "/work"
CONTAINER_SRC = "/app/src"


class PredicateKeyError(RuntimeError):
    """predicate_key cannot be taken from the container: the build stops (no silent fallback)."""


# --- relation_texts.txt ----------------------------------------------------------------------
def write_relation_texts(path: Path, relation_texts: Iterable[str]) -> list[str]:
    """Every distinct relation_text, sorted, one per line."""
    texts = sorted(set(relation_texts))
    bad = [t for t in texts if not t or t != t.strip() or "\n" in t or "\r" in t]
    if bad:
        raise PredicateKeyError(f"relation_text cannot be written one per line: {bad[:3]!r}")
    write_text_atomic(path, "".join(t + "\n" for t in texts))
    return texts


def read_relation_texts(path: Path) -> list[str]:
    return [line for line in path.read_text(encoding="utf-8").split("\n") if line]


# --- inside the container --------------------------------------------------------------------
def compute_key_table(texts: list[str], lemmatizer: Lemmatizer) -> dict[str, Any]:
    keys = LemmatizerKeys(lemmatizer)
    return {
        "format": FORMAT,
        "lemmatizer": {
            "name": lemmatizer.name,
            "version": lemmatizer.version,
            **getattr(lemmatizer, "details", {}),
        },
        "predicate_keys": {text: keys.key(text) for text in texts},
    }


def run_worker(texts_path: Path, out_path: Path, lemmatizer: Lemmatizer) -> dict[str, Any]:
    texts = read_relation_texts(texts_path)
    table = compute_key_table(texts, lemmatizer)
    write_text_atomic(out_path, canonical_json(table) + "\n")
    return table


# --- K7 side: read the container's file ------------------------------------------------------
class PrecomputedKeys:
    """predicate_keys.json as a KeySource; a relation_text missing from it stops the build."""

    def __init__(self, table: dict[str, str], lemmatizer: dict[str, str], sha256: str) -> None:
        self.table = table
        self.lemmatizer = lemmatizer
        self.sha256 = sha256

    @classmethod
    def load(cls, path: Path, expected_texts: list[str]) -> PrecomputedKeys:
        if not path.is_file():
            raise PredicateKeyError(f"{path} was not written by the spaCy container")
        raw = path.read_bytes()
        try:
            data = json.loads(raw)
        except json.JSONDecodeError as exc:
            raise PredicateKeyError(f"{path} is not valid JSON: {exc}") from exc
        if not isinstance(data, dict) or data.get("format") != FORMAT:
            raise PredicateKeyError(f"{path} is not a {FORMAT} file")
        table = data.get("predicate_keys")
        if not isinstance(table, dict) or not all(
            isinstance(k, str) and isinstance(v, str) and v.strip() for k, v in table.items()
        ):
            raise PredicateKeyError(f"{path}: predicate_keys must map text to a non-empty key")
        missing = [t for t in expected_texts if t not in table]
        if missing:
            raise PredicateKeyError(
                f"{len(missing)} relation_text(s) have no predicate_key in {path}: {missing[:3]!r}"
            )
        return cls(table, dict(data["lemmatizer"]), sha256_bytes(raw))

    def key(self, relation_text: str) -> str:
        try:
            return self.table[relation_text]
        except KeyError:
            raise PredicateKeyError(
                f"no predicate_key for relation_text {relation_text!r} in {KEYS_FILE}"
            ) from None

    def describe(self) -> dict[str, Any]:
        """What run_config.json records about the keys K7 used."""
        return {
            "container_lemmatizer": self.lemmatizer,
            "predicate_keys_file": KEYS_FILE,
            "predicate_keys_sha256": self.sha256,
        }


# --- K7 side: run the container --------------------------------------------------------------
class KeyRunner(Protocol):
    def prepare(self) -> dict[str, Any]:
        """Check at K0 that the keys can be computed; return what run_config.json records."""
        ...

    def run(self, texts_path: Path, out_path: Path) -> None: ...


class DockerKeyRunner:
    def __init__(self, image: str, model: str, *, docker: str = "docker") -> None:
        self.image = image
        self.model = model
        self.docker = docker
        self.image_id: str | None = None

    def _executable(self) -> str:
        found = shutil.which(self.docker)
        if found is None:
            raise PredicateKeyError(
                "claims.lemmatizer=spacy_docker needs Docker, which is not installed or not on "
                "PATH (docs/DECISIONS.md D-ENV-1)"
            )
        return found

    def prepare(self) -> dict[str, Any]:
        result = subprocess.run(
            [self._executable(), "image", "inspect", "--format", "{{.Id}}", self.image],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        if result.returncode != 0 or not result.stdout.strip():
            raise PredicateKeyError(
                f"Docker image {self.image!r} is not available ({result.stderr.strip()[:200]}); "
                f"build it with: docker build -t {self.image} {DOCKERFILE_DIR}"
            )
        self.image_id = result.stdout.strip()
        # K0.4: the version of the spaCy model installed in the image (compared with spacy.version)
        probe = subprocess.run(
            [
                self._executable(),
                "run",
                "--rm",
                "--network",
                "none",
                self.image_id,
                "python",
                "-c",
                "import importlib.metadata as m, spacy, sys; "
                "print(spacy.__version__, m.version(sys.argv[1]))",
                self.model,
            ],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        versions = probe.stdout.split()
        if probe.returncode != 0 or len(versions) != 2:
            raise PredicateKeyError(
                f"cannot read the spaCy model version in {self.image!r}: "
                f"{probe.stderr.strip()[-300:]}"
            )
        return {
            "name": "spacy_docker",
            "docker_image": self.image,
            "docker_image_id": self.image_id,
            "spacy_version": versions[0],
            "spacy_model": self.model,
            "spacy_model_version": versions[1],
        }

    def command(self, texts_path: Path, out_path: Path) -> list[str]:
        work = Path(texts_path).resolve().parent
        if Path(out_path).resolve().parent != work:
            raise ValueError("relation_texts.txt and predicate_keys.json must share a directory")
        command = [self._executable(), "run", "--rm", "--network", "none"]
        if hasattr(os, "getuid"):  # Linux / macOS hosts: do not leave root-owned files behind
            command += ["--user", f"{os.getuid()}:{os.getgid()}"]
        command += [
            "--mount",
            f"type=bind,source={work},target={CONTAINER_WORK}",
            "--mount",
            f"type=bind,source={SRC_DIR},target={CONTAINER_SRC},readonly",
            "-e",
            f"PYTHONPATH={CONTAINER_SRC}",
            "-e",
            "PYTHONDONTWRITEBYTECODE=1",
            self.image_id or self.image,  # the exact image recorded at K0
            "python",
            "-m",
            "scigraph.predicate_keys",
            "--texts",
            f"{CONTAINER_WORK}/{Path(texts_path).name}",
            "--out",
            f"{CONTAINER_WORK}/{Path(out_path).name}",
            "--model",
            self.model,
        ]
        return command

    def run(self, texts_path: Path, out_path: Path) -> None:
        result = subprocess.run(
            self.command(texts_path, out_path),
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        if result.returncode != 0:
            raise PredicateKeyError(
                f"spaCy container failed (exit {result.returncode}): {result.stderr.strip()[-500:]}"
            )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        prog="python -m scigraph.predicate_keys",
        description="relation_texts.txt -> predicate_keys.json with spaCy (runs in the container)",
    )
    parser.add_argument("--texts", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--model", default="en_core_web_sm")
    args = parser.parse_args(argv)
    from scigraph.text.lemma import SpacyLemmatizer

    table = run_worker(Path(args.texts), Path(args.out), SpacyLemmatizer(args.model))
    print(f"{len(table['predicate_keys'])} predicate keys ({table['lemmatizer']['version']})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
