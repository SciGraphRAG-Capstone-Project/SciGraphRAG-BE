"""Composition root for the durable RabbitMQ worker runtime."""

import asyncio
import logging

import aio_pika

from scigraphrag.application.use_cases.process_paper import ProcessPaper
from scigraphrag.bootstrap.worker_config import WorkerSettings
from scigraphrag.infrastructure.neo4j.execution_store import Neo4jExecutionStore
from scigraphrag.infrastructure.object_storage.s3_artifact_store import S3ArtifactStore
from scigraphrag.infrastructure.paper_sources.docling_parser import DoclingPdfParser
from scigraphrag.infrastructure.rabbitmq.consumer import PaperProcessingConsumer
from scigraphrag.infrastructure.rabbitmq.publisher import OutboxPublisher, RabbitRetryPublisher
from scigraphrag.infrastructure.rabbitmq.topology import declare_topology

LOGGER = logging.getLogger(__name__)


async def run_worker(settings: WorkerSettings) -> None:
    store = Neo4jExecutionStore.connect(
        settings.neo4j_uri,
        settings.neo4j_username,
        settings.neo4j_password,
        settings.neo4j_database,
    )
    try:
        await asyncio.to_thread(store.ensure_schema)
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
        use_case = ProcessPaper(DoclingPdfParser(), sources, artifacts)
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
            publisher = OutboxPublisher(store, topology.event_exchange)
            LOGGER.info("AI Worker ready")
            while True:
                published = await publisher.publish_pending()
                await asyncio.sleep(0.25 if published else 1.0)
    finally:
        await asyncio.to_thread(store.close)
