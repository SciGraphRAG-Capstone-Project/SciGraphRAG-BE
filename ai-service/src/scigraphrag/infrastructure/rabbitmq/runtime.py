"""Composition root for the durable RabbitMQ worker runtime."""

import asyncio
import logging
import os
from pathlib import Path

import aio_pika

from scigraphrag.application.use_cases.build_graph import BuildGraph
from scigraphrag.application.use_cases.process_paper import ProcessPaper
from scigraphrag.bootstrap.model_provider_config import ModelProviderSettings
from scigraphrag.bootstrap.worker_config import WorkerSettings
from scigraphrag.infrastructure.model_providers.openai_compatible import (
    OpenAICompatibleEmbeddingProvider,
    OpenAICompatibleLlmProvider,
)
from scigraphrag.infrastructure.neo4j.execution_store import Neo4jExecutionStore
from scigraphrag.infrastructure.neo4j.graph_build_store import Neo4jGraphBuildStore
from scigraphrag.infrastructure.neo4j.graph_importer import Neo4jGraphImporter
from scigraphrag.infrastructure.object_storage.s3_artifact_store import S3ArtifactStore
from scigraphrag.infrastructure.paper_sources.docling_parser import DoclingPdfParser
from scigraphrag.infrastructure.rabbitmq.consumer import PaperProcessingConsumer
from scigraphrag.infrastructure.rabbitmq.graph_build_consumer import GraphBuildConsumer
from scigraphrag.infrastructure.rabbitmq.publisher import (
    GraphRabbitRetryPublisher,
    OutboxPublisher,
    RabbitRetryPublisher,
)
from scigraphrag.infrastructure.rabbitmq.topology import declare_topology
from scigraphrag.pipeline.graph.build import GraphExtractor
from scigraphrag.pipeline.graph.pipeline_selection import is_full_scigraph_pipeline
from scigraphrag.pipeline.graph.research_build import build_pdf_with_scigraph
from scigraphrag.pipeline.graph.research_keys import IsolatedSpacyKeyRunner

LOGGER = logging.getLogger(__name__)


async def run_worker(settings: WorkerSettings) -> None:
    models = ModelProviderSettings.from_environment()
    store = Neo4jExecutionStore.connect(
        settings.neo4j_uri,
        settings.neo4j_username,
        settings.neo4j_password,
        settings.neo4j_database,
    )
    build_store = Neo4jGraphBuildStore.connect(
        settings.neo4j_uri,
        settings.neo4j_username,
        settings.neo4j_password,
        settings.neo4j_database,
    )
    importer = Neo4jGraphImporter.connect(
        settings.neo4j_uri,
        settings.neo4j_username,
        settings.neo4j_password,
        settings.neo4j_database,
        embedding_dimensions=models.embedding_dimensions,
    )
    try:
        await asyncio.to_thread(store.ensure_schema)
        await asyncio.to_thread(importer.ensure_schema)
        sources = S3ArtifactStore(
            bucket=settings.source_s3_bucket,
            endpoint_url=settings.s3_endpoint_url,
            region_name=settings.aws_region,
        )
        artifacts = S3ArtifactStore(
            bucket=settings.artifact_s3_bucket,
            endpoint_url=settings.s3_endpoint_url,
            region_name=settings.aws_region,
        )
        embeddings = OpenAICompatibleEmbeddingProvider(
            models.embedding,
            dimensions=models.embedding_dimensions,
            timeout_seconds=models.request_timeout_seconds,
        )
        use_case = ProcessPaper(DoclingPdfParser(), sources, artifacts, embeddings)
        llm = OpenAICompatibleLlmProvider(
            models.llm,
            timeout_seconds=models.request_timeout_seconds,
            min_request_interval_seconds=models.llm_min_request_interval_seconds,
            max_attempts=models.llm_request_max_attempts,
            retry_base_seconds=models.llm_retry_base_seconds,
        )
        graph_use_case = BuildGraph(
            sources,
            artifacts,
            GraphExtractor(
                llm,
                embeddings,
                llm_max_output_tokens=models.llm_max_output_tokens,
                checkpoint_store=artifacts,
            ),
            importer,
            models,
            research_builder=(
                lambda manifest, parsed, directory: (
                    build_pdf_with_scigraph(
                        manifest,
                        parsed,
                        directory,
                        ollama_url=os.environ.get("AI_SCIGRAPH_OLLAMA_URL", ""),
                        key_runner=IsolatedSpacyKeyRunner(
                            Path(
                                os.environ.get(
                                    "AI_SCIGRAPH_SPACY_PYTHON", "/app/.spacy-venv/bin/python"
                                )
                            )
                        ),
                        models=models,
                        cache_root=(
                            Path(os.environ["AI_BUILD_WORK_DIR"]) / "shared-llm-cache"
                            if os.environ.get("AI_BUILD_WORK_DIR")
                            else None
                        ),
                    )
                    if is_full_scigraph_pipeline(models.pipeline_config_id)
                    else None
                )
            ),
            build_work_dir=Path(os.environ["AI_BUILD_WORK_DIR"])
            if os.environ.get("AI_BUILD_WORK_DIR")
            else None,
        )
        connection = await aio_pika.connect_robust(settings.rabbitmq_url)
        async with connection:
            channel = await connection.channel(publisher_confirms=True)
            await channel.set_qos(prefetch_count=1)
            topology = await declare_topology(channel)
            consumer = PaperProcessingConsumer(
                store,
                use_case,
                RabbitRetryPublisher(topology.retry_exchange),
            )
            await topology.process_queue.consume(consumer, no_ack=False)
            graph_consumer = GraphBuildConsumer(
                build_store,
                graph_use_case,
                GraphRabbitRetryPublisher(topology.retry_exchange),
            )
            await topology.build_graph_queue.consume(graph_consumer, no_ack=False)
            publisher = OutboxPublisher(store, topology.event_exchange)
            LOGGER.info("AI Worker ready")
            while True:
                published = await publisher.publish_pending()
                await asyncio.sleep(0.25 if published else 1.0)
    finally:
        await asyncio.to_thread(store.close)
        await asyncio.to_thread(build_store.close)
        await asyncio.to_thread(importer.close)
