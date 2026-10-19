# SciGraphRAG Backend

The local dependency stack for Core contains PostgreSQL, RabbitMQ, and LocalStack S3. It does not start a Core runtime or any AI runtime.

1. Copy `.env.example` to `.env` and replace every `CHANGE_ME` value.
2. Start the dependencies with `docker compose up -d`.
3. Inspect readiness with `docker compose ps`.
4. Stop the stack with `docker compose down`.

Local ports bind to `127.0.0.1` only. LocalStack creates the bucket named by `S3_CORE_BUCKET`, validates presigned URL signatures, expiry, and regular SigV4-signed requests, and uses the dummy `test` AWS credential pair from `.env.example`. LocalStack does not replace Core authorization checks. Production must omit the LocalStack endpoint and use AWS S3 with workload credentials supplied through an IAM Role.

The compose file builds a local/test-only hardened overlay from LocalStack `2026.08.3`. The overlay applies available Debian security updates and reviewed Python security fixes without changing the LocalStack service contract. It requires a LocalStack account token in the untracked `.env` file, but it does not require an AWS account. Never commit the LocalStack token. The exact production/release digest remains governed by `ARCH-P04`.

Neo4j is intentionally absent from this Core bootstrap stack. Core must never connect to it.
