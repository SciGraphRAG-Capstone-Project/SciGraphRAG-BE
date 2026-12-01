"""Verify the shared AWS S3 development configuration without printing secrets."""

from __future__ import annotations

import argparse
from pathlib import Path
from uuid import uuid4

import boto3  # type: ignore[import-untyped]

REQUIRED = (
    "AWS_REGION",
    "AWS_ACCESS_KEY_ID",
    "AWS_SECRET_ACCESS_KEY",
    "S3_CORE_BUCKET",
    "S3_AI_BUCKET",
)


def load_env(path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    for line_number, raw_line in enumerate(path.read_text(encoding="utf-8-sig").splitlines(), 1):
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        if "=" not in line:
            raise ValueError(f"Invalid .env line {line_number}: expected NAME=value")
        name, value = line.split("=", 1)
        values[name.strip()] = value.strip().strip('"').strip("'")
    return values


def required(values: dict[str, str], name: str) -> str:
    value = values.get(name, "").strip()
    if not value or value.startswith("CHANGE_ME") or value == "test":
        raise ValueError(f"{name} is missing or still uses a placeholder")
    return value


def verify_bucket(client: object, bucket: str) -> None:
    key = f"_connectivity-check/{uuid4()}.txt"
    body = b"scigraphrag-s3-connectivity-check"
    # The boto3 client is intentionally kept dynamically typed so this script
    # does not need the optional boto3 stubs package.
    client.get_bucket_location(Bucket=bucket)  # type: ignore[attr-defined]
    uploaded = False
    try:
        client.put_object(  # type: ignore[attr-defined]
            Bucket=bucket,
            Key=key,
            Body=body,
            ContentType="text/plain",
        )
        uploaded = True
        response = client.get_object(Bucket=bucket, Key=key)  # type: ignore[attr-defined]
        if response["Body"].read() != body:
            raise RuntimeError(f"Read-back content mismatch for bucket {bucket}")
    finally:
        if uploaded:
            client.delete_object(Bucket=bucket, Key=key)  # type: ignore[attr-defined]


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--env-file", type=Path, default=Path(".env"))
    args = parser.parse_args()
    values = load_env(args.env_file)
    for name in REQUIRED:
        required(values, name)
    if (
        values.get("CORE_S3_ENDPOINT_URL", "").strip()
        or values.get("AI_S3_ENDPOINT_URL", "").strip()
    ):
        raise ValueError(
            "AWS mode requires CORE_S3_ENDPOINT_URL and AI_S3_ENDPOINT_URL to be empty"
        )

    core_bucket = required(values, "S3_CORE_BUCKET")
    ai_bucket = required(values, "S3_AI_BUCKET")
    if core_bucket == ai_bucket:
        raise ValueError("S3_CORE_BUCKET and S3_AI_BUCKET must be different")

    client = boto3.client(
        "s3",
        region_name=required(values, "AWS_REGION"),
        aws_access_key_id=required(values, "AWS_ACCESS_KEY_ID"),
        aws_secret_access_key=required(values, "AWS_SECRET_ACCESS_KEY"),
        aws_session_token=values.get("AWS_SESSION_TOKEN") or None,
    )
    for label, bucket in (("Core paper", core_bucket), ("AI artifact", ai_bucket)):
        verify_bucket(client, bucket)
        print(f"OK: {label} bucket is writable and readable ({bucket})")


if __name__ == "__main__":
    main()
