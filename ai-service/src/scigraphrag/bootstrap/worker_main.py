"""Durable AI Worker process entrypoint."""

import asyncio
from dataclasses import dataclass
from typing import Literal

from scigraphrag.bootstrap.worker_config import WorkerSettings
from scigraphrag.infrastructure.rabbitmq.runtime import run_worker


@dataclass(frozen=True, slots=True)
class WorkerBootstrap:
    """Immutable identity of the non-HTTP worker runtime."""

    service_name: str
    runtime: Literal["worker"]


def create_worker_bootstrap() -> WorkerBootstrap:
    """Create worker bootstrap metadata without opening an HTTP listener."""
    return WorkerBootstrap(service_name="scigraphrag-ai-worker", runtime="worker")


def main() -> None:
    """Validate configuration and run the non-HTTP worker until shutdown."""
    create_worker_bootstrap()
    asyncio.run(run_worker(WorkerSettings.from_environment()))


if __name__ == "__main__":
    main()
