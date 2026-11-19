# SciGraphRAG Backend

## Service onboarding

- AI API/Worker setup, quality gates, runtime commands, and Windows troubleshooting:
  [`ai-service/README.md`](ai-service/README.md)
- Core local dependencies and runtime setup: continue with the sections below.

The local dependency stack contains PostgreSQL, RabbitMQ, Neo4j, and LocalStack S3. It does not start a Core runtime or any AI runtime.

1. Copy `.env.example` to `.env` and replace every `CHANGE_ME` value.
2. Start the dependencies with `docker compose up -d`.
3. Inspect readiness with `docker compose ps`.
4. Stop the stack with `docker compose down`.

Local ports bind to `127.0.0.1` only. LocalStack creates the bucket named by `S3_CORE_BUCKET`, validates presigned URL signatures, expiry, and regular SigV4-signed requests, and uses the dummy `test` AWS credential pair from `.env.example`. LocalStack does not replace Core authorization checks. Production must omit the LocalStack endpoint and use AWS S3 with workload credentials supplied through an IAM Role.

The compose file builds a local/test-only hardened overlay from LocalStack `2026.08.3`. The overlay applies available Debian security updates and reviewed Python security fixes without changing the LocalStack service contract. It requires a LocalStack account token in the untracked `.env` file, but it does not require an AWS account. Never commit the LocalStack token. The exact production/release digest remains governed by `ARCH-P04`.

Neo4j is available only for the AI runtime. Core must never connect to it or receive its credentials.

## Local Core and Swagger UI

Run `com.scigraphrag.core.CoreApplication` from IntelliJ with JDK 21, the `local` Spring profile, and the variables from the untracked root `.env` file. Docker Compose does not start the Core JVM.

After Core starts on its default local address, interactive documentation is available at:

- Swagger UI: `http://localhost:8080/swagger-ui.html`
- Generated OpenAPI JSON: `http://localhost:8080/v3/api-docs`
- Generated OpenAPI YAML: `http://localhost:8080/v3/api-docs.yaml`

Use the Swagger UI `Authorize` action for an access JWT. Login/refresh cookies remain `HttpOnly` browser cookies and are not copied into the OpenAPI payload. Runtime documentation is local-only and disabled by default and in production. `Harness/docs/06-api-contract.yaml` remains the authoritative API contract; generated documentation is only a development view.

`CORE_LOCAL_API_ORIGIN` must exactly match the origin hosting local Swagger UI (default `http://localhost:8080`) so its browser can call refresh/logout without weakening the configured frontend origin. Change it together with the local Core address or port.
