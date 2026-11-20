# SciGraphRAG Backend

## Service onboarding

- AI API/Worker setup, quality gates, runtime commands, and Windows troubleshooting:
  [`ai-service/README.md`](ai-service/README.md)
- Core local dependencies and runtime setup: continue with the sections below.

The local Compose stack builds and starts Gateway, Core, AI API, AI Worker, PostgreSQL, RabbitMQ, Neo4j, and LocalStack S3. Application and developer ports bind to `127.0.0.1`; Core (`8081`) and AI API (`8082`) direct Swagger ports are local debugging only. Gateway (`8080`) hosts the public Swagger UI and forwards `/api/v1/**` to Core.

1. Copy `.env.example` to `.env` and replace every `CHANGE_ME` value.
2. Build and start the complete local stack with `docker compose up --build -d`.
3. Inspect readiness with `docker compose ps`.
4. Stop the stack with `docker compose down`.

Local ports bind to `127.0.0.1` only. LocalStack creates the bucket named by `S3_CORE_BUCKET`, validates presigned URL signatures, expiry, and regular SigV4-signed requests, and uses the dummy `test` AWS credential pair from `.env.example`. LocalStack does not replace Core authorization checks. Production must omit the LocalStack endpoint and use AWS S3 with workload credentials supplied through an IAM Role.

The compose file builds a local/test-only hardened overlay from LocalStack `2026.08.3`. The overlay applies available Debian security updates and reviewed Python security fixes without changing the LocalStack service contract. It requires a LocalStack account token in the untracked `.env` file, but it does not require an AWS account. Never commit the LocalStack token. The exact production/release digest remains governed by `ARCH-P04`.

Neo4j is available only for the AI runtime. Core must never connect to it or receive its credentials.

## Local Core and Swagger UI

To run the application processes from IntelliJ, start the local dependencies first, then:

1. Run `com.scigraphrag.core.CoreApplication` with JDK 21, profile `local`, and the variables from the untracked root `.env` file. It binds to `127.0.0.1:8081` and creates a local RSA key pair in `${user.home}/.scigraphrag/local-jwt` on first start.
2. Run `com.scigraphrag.gateway.GatewayApplication` with profile `local`. It binds to `127.0.0.1:8080`, forwards Core requests to `http://localhost:8081`, and reads that public key. Start Core first so the key exists.
3. Run the Python AI API entrypoint with `AI_API_LOCAL_DOCS_ENABLED=true`; it binds to `127.0.0.1:8082` by default. Run the AI Worker entrypoint separately; it has no HTTP port. See [`ai-service/README.md`](ai-service/README.md) for Python setup and entrypoints.

For Docker Compose, `SERVER_PORT=8080` keeps Core on container port 8080, and the host mapping exposes it at `8081`. Compose supplies its own shared RSA key volume and AI API container port 8000.

Interactive documentation is available at:

- Gateway Swagger UI: `http://localhost:8080/swagger-ui.html` (Core Public API dropdown; Try it out uses Gateway)
- Core direct Swagger UI: `http://localhost:8081/swagger-ui.html` (local debugging)
- AI API direct Swagger UI: `http://localhost:8082/docs` (local debugging; currently no API routes)
- Core generated OpenAPI through Gateway: `http://localhost:8080/v3/api-docs/core`

Use the Swagger UI `Authorize` action for an access JWT. Login/refresh cookies remain `HttpOnly` browser cookies and are not copied into the OpenAPI payload. Runtime documentation is local-only and disabled by default and in production. `Harness/docs/06-api-contract.yaml` remains the authoritative API contract; generated documentation is only a development view.

Compose shares an ephemeral local RSA key pair between Core and Gateway so Gateway can reject malformed, expired, wrong-issuer, wrong-audience, or invalid-signature access tokens before proxying. Production keys remain external secrets and are not part of the local Compose volume. Core allowlists only the exact local origins `http://localhost:8080` and `http://localhost:8081` for local documentation CORS/CSRF checks.
