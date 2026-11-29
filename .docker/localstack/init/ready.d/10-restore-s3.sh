#!/bin/sh
set -eu

/opt/code/localstack/.venv/bin/python /opt/scigraphrag/s3_persistence.py restore
