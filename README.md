# SciGraphRAG Backend

## Service onboarding

- AI API/Worker setup, quality gates, runtime commands, and Windows troubleshooting:
  [`ai-service/README.md`](ai-service/README.md)
- Core local dependencies and runtime setup: continue with the sections below.

The local Compose stack builds and starts Gateway, Core, AI API, AI Worker, PostgreSQL, RabbitMQ, and Neo4j. Paper sources and processing artifacts are stored in shared AWS S3 development buckets configured through `.env`. Application and developer ports bind to `127.0.0.1`; Core (`8081`) and AI API (`8082`) direct Swagger ports are local debugging only. Gateway (`8080`) hosts the public Swagger UI and forwards `/api/v1/**` to Core.

1. Create the shared AWS S3 resources and IAM credential by following [`docs/aws-s3-local-development.md`](docs/aws-s3-local-development.md).
2. Copy `.env.example` to `.env`, replace every `CHANGE_ME` value, and leave `CORE_S3_ENDPOINT_URL` and `AI_S3_ENDPOINT_URL` empty.
3. Build and start the complete local stack with `docker compose up --build -d`.
4. Inspect readiness with `docker compose ps`.
5. Stop the stack with `docker compose down`.

Local ports bind to `127.0.0.1` only. Both Core and AI Worker use the AWS SDK default credential chain. Compose passes the dedicated development credential from `.env`; production should instead use temporary workload credentials supplied through an IAM Role.

LocalStack remains available only as an opt-in fallback under the `local-s3` Compose profile. It is not started by the normal AWS-backed command.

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
