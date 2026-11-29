"""Persist the local S3 buckets across graceful LocalStack restarts.

LocalStack's in-memory S3 provider can be recreated independently from the
named volume.  The container entrypoint saves an API-level backup before a
graceful stop, and the READY hook restores it on startup.  The backup includes
the metadata required by the AI artifact integrity checks.
"""

from __future__ import annotations

import json
import os
import shutil
import sys
from pathlib import Path
from typing import Any

import boto3


BACKUP_ROOT = Path("/var/lib/localstack/s3-backup")
ENDPOINT_URL = "http://127.0.0.1:4566"
BUCKETS = tuple(
    bucket
    for bucket in (os.environ.get("S3_CORE_BUCKET"), os.environ.get("S3_AI_BUCKET"))
    if bucket
)


def client() -> Any:
    return boto3.client(
        "s3",
        endpoint_url=ENDPOINT_URL,
        region_name=os.environ.get("AWS_DEFAULT_REGION", "us-east-1"),
        aws_access_key_id=os.environ.get("AWS_ACCESS_KEY_ID", "test"),
        aws_secret_access_key=os.environ.get("AWS_SECRET_ACCESS_KEY", "test"),
    )


def backup() -> None:
    s3 = client()
    BACKUP_ROOT.mkdir(parents=True, exist_ok=True)
    for bucket in BUCKETS:
        destination = BACKUP_ROOT / bucket
        temporary = BACKUP_ROOT / f".{bucket}.tmp"
        shutil.rmtree(temporary, ignore_errors=True)
        temporary.mkdir(parents=True)
        records: list[dict[str, Any]] = []
        paginator = s3.get_paginator("list_objects_v2")
        for page in paginator.paginate(Bucket=bucket):
            for item in page.get("Contents", []):
                key = item["Key"]
                response = s3.get_object(Bucket=bucket, Key=key)
                object_number = len(records)
                object_path = temporary / f"{object_number:08d}.bin"
                object_path.write_bytes(response["Body"].read())
                records.append(
                    {
                        "key": key,
                        "file": object_path.name,
                        "contentType": response.get("ContentType"),
                        "contentEncoding": response.get("ContentEncoding"),
                        "metadata": response.get("Metadata", {}),
                    }
                )
        (temporary / "manifest.json").write_text(
            json.dumps(records, ensure_ascii=False, sort_keys=True), encoding="utf-8"
        )
        shutil.rmtree(destination, ignore_errors=True)
        temporary.replace(destination)
        print(f"Persisted {len(records)} object(s) from {bucket}", flush=True)


def restore() -> None:
    s3 = client()
    for bucket in BUCKETS:
        try:
            s3.head_bucket(Bucket=bucket)
        except s3.exceptions.ClientError:
            s3.create_bucket(Bucket=bucket)
        source = BACKUP_ROOT / bucket
        manifest_path = source / "manifest.json"
        if not manifest_path.exists():
            continue
        records = json.loads(manifest_path.read_text(encoding="utf-8"))
        for record in records:
            arguments: dict[str, Any] = {
                "Bucket": bucket,
                "Key": record["key"],
                "Body": (source / record["file"]).read_bytes(),
                "Metadata": record.get("metadata", {}),
            }
            if record.get("contentType"):
                arguments["ContentType"] = record["contentType"]
            if record.get("contentEncoding"):
                arguments["ContentEncoding"] = record["contentEncoding"]
            s3.put_object(**arguments)
        print(f"Restored {len(records)} object(s) into {bucket}", flush=True)


if __name__ == "__main__":
    action = sys.argv[1] if len(sys.argv) == 2 else ""
    if action == "backup":
        backup()
    elif action == "restore":
        restore()
    else:
        raise SystemExit("usage: s3_persistence.py {backup|restore}")
