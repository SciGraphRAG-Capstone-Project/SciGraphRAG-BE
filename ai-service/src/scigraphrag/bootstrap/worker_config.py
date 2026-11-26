"""Validated external configuration for the private AI Worker."""

import os
from dataclasses import dataclass


@dataclass(frozen=True, slots=True)
class WorkerSettings:
    rabbitmq_url: str
    neo4j_uri: str
    neo4j_username: str
    neo4j_password: str
    neo4j_database: str
    source_s3_bucket: str
    artifact_s3_bucket: str
    aws_region: str
    s3_endpoint_url: str | None

    @classmethod
    def from_environment(cls) -> "WorkerSettings":
        endpoint = os.environ.get("AI_S3_ENDPOINT_URL")
        return cls(
            rabbitmq_url=_required("AI_RABBITMQ_URL"),
            neo4j_uri=_required("AI_NEO4J_URI"),
            neo4j_username=_required("AI_NEO4J_USERNAME"),
            neo4j_password=_required("AI_NEO4J_PASSWORD"),
            neo4j_database=os.environ.get("AI_NEO4J_DATABASE", "neo4j"),
            source_s3_bucket=_required("AI_SOURCE_S3_BUCKET"),
            artifact_s3_bucket=_required("AI_ARTIFACT_S3_BUCKET"),
            aws_region=os.environ.get("AWS_REGION", "us-east-1"),
            s3_endpoint_url=endpoint if endpoint else None,
        )


def _required(name: str) -> str:
    value = os.environ.get(name, "").strip()
    if not value:
        raise RuntimeError(f"Required worker configuration is missing: {name}")
    return value
