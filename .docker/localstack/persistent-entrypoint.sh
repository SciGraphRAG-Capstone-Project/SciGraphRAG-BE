#!/bin/sh
set -u

LOCALSTACK_PID=""
BACKUP_FINISHED=0

backup_and_stop() {
    if [ "$BACKUP_FINISHED" -eq 0 ]; then
        BACKUP_FINISHED=1
        echo "Persisting local S3 data before LocalStack shutdown"
        if ! /opt/code/localstack/.venv/bin/python \
            /opt/scigraphrag/s3_persistence.py backup; then
            echo "WARNING: local S3 backup failed; keeping the previous backup" >&2
        fi
    fi

    if [ -n "$LOCALSTACK_PID" ] && kill -0 "$LOCALSTACK_PID" 2>/dev/null; then
        kill -TERM "$LOCALSTACK_PID"
    fi
}

trap backup_and_stop TERM INT

docker-entrypoint.sh "$@" &
LOCALSTACK_PID=$!

wait "$LOCALSTACK_PID"
STATUS=$?
trap - TERM INT
exit "$STATUS"
