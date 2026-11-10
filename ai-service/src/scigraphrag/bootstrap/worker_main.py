"""Durable AI Worker process bootstrap.

RabbitMQ consumption belongs to AI-201. This module provides a distinct,
importable process boundary without inventing broker behavior in AI-001.
"""

from dataclasses import dataclass
from typing import Literal


@dataclass(frozen=True, slots=True)
class WorkerBootstrap:
    """Immutable identity of the non-HTTP worker runtime."""

    service_name: str
    runtime: Literal["worker"]


def create_worker_bootstrap() -> WorkerBootstrap:
    """Create worker bootstrap metadata without opening an HTTP listener."""
    return WorkerBootstrap(service_name="scigraphrag-ai-worker", runtime="worker")


def main() -> None:
    """Initialize the worker process boundary.

    The RabbitMQ run loop is intentionally deferred to AI-201. Returning here
    makes the AI-001 console entrypoint safe for package and image smoke checks.
    """
    create_worker_bootstrap()


if __name__ == "__main__":
    main()
