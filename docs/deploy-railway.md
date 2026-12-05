# Deploy SciGraphRAG with Railway and Vercel

This guide describes the production topology. `docker-compose.yml` remains the local development stack. Do not copy the local `.env` into a cloud dashboard or commit credentials.

## Before creating services

- Use a release branch that has passing GitHub Actions checks. The backend workflow runs Gateway, Core, and AI checks on pull requests and pushes to `main`. The current Core JaCoCo gate must pass before enabling a gated production deployment.
- The FE uses its own Vercel origin for `/api/v1/**`; `vercel.ts` proxies these requests to Railway Gateway. This keeps the refresh cookie on the FE origin with `SameSite=Strict` even without a custom domain. Do not set `VITE_API_BASE_URL` on Vercel. Verify login, refresh, logout, and the maximum supported PDF upload through the live proxy before release. Vercel limits external-proxy response time; long-running AI work belongs on the worker queue.
- Provision AWS S3 buckets for Core paper sources and AI artifacts, a verified Resend sending domain, a Google web client if Google sign-in is enabled, and the approved model provider. Store their credentials only in service secrets. Production S3 uses AWS S3 per the architecture baseline.
- Generate one production RSA key pair outside Git. Core receives both PEM strings through `CORE_SECURITY_JWT_PRIVATE_KEY` and `CORE_SECURITY_JWT_PUBLIC_KEY`. Gateway receives the same public PEM through `GATEWAY_JWT_PUBLIC_KEY`. Its container entrypoint writes that public key to an ephemeral file before Java starts. Use Railway's sealed variables for the private key and other credentials.

## Railway project

This topology needs seven Railway services: four application processes plus PostgreSQL, RabbitMQ, and Neo4j. Railway Trial currently allows at most five services per project, and its resource limits are too small for this full stack. Use a plan that permits all seven services and sufficient RAM, or host some databases elsewhere before creating the project. Check the current Railway limits and expected usage before choosing a paid plan.

Create one Railway project and select one region for its services and databases. For users in Thailand, start with Railway's Southeast Asia (Singapore) region. Connect `SciGraphRAG-BE` from GitHub. Create these services from the same repository, each with the indicated root directory and Dockerfile:

| Service | Root directory | Source | Start command | Exposure |
| --- | --- | --- | --- | --- |
| Gateway | `/gateway-service` | GitHub, Dockerfile | Dockerfile entrypoint | Public HTTPS domain, port `8080` |
| Core | `/core-service` | GitHub, Dockerfile | Dockerfile entrypoint | Private network, port `8080` |
| AI API | `/ai-service` | GitHub, Dockerfile | Dockerfile CMD | Private network, port `8000` |
| AI Worker | `/ai-service` | GitHub, Dockerfile | `scigraphrag-ai-worker` | No public domain or inbound port |

Set `PORT=8080` on Gateway and Core, `PORT=8000` on AI API. Set `SERVER_PORT=8080` on Core and `AI_API_HOST=0.0.0.0`, `AI_API_PORT=8000` on AI API. Configure health checks `/actuator/health` on Gateway/Core and `/internal/health` on AI API. The Worker does not have an HTTP health check.

Create PostgreSQL with persistent storage. Add RabbitMQ and Neo4j as separate private services with persistent volumes and backups. Do not expose their management interfaces or database ports to the public Internet. Railway templates can help with initial setup, but inspect their image version, volume path, credentials, exposed ports, and backup behavior before using them.

## Service variables

Use Railway reference variables where possible for private hostnames and database credentials. Use the actual private hostnames shown by Railway; names below are examples, not literal deployment values.

| Service | Required configuration groups |
| --- | --- |
| Gateway | `CORE_SERVICE_URL=http://<core-private-host>:8080`; `GATEWAY_CORS_ALLOWED_ORIGINS=https://<vercel-production-domain>`; `GATEWAY_JWT_PUBLIC_KEY`; `GATEWAY_JWT_ISSUER`; `GATEWAY_JWT_AUDIENCE` |
| Core | `SPRING_PROFILES_ACTIVE=prod`; `SERVER_PORT=8080`; `CORE_DB_URL` (JDBC PostgreSQL URL), `CORE_DB_USERNAME`, `CORE_DB_PASSWORD`; `CORE_RABBITMQ_ADDRESSES`, `CORE_RABBITMQ_USERNAME`, `CORE_RABBITMQ_PASSWORD`, `CORE_RABBITMQ_SSL_ENABLED` (set according to the broker connection); `CORE_AI_API_BASE_URL=http://<ai-api-private-host>:8000`; `CORE_AI_SERVICE_TOKEN`; `CORE_RESEND_API_KEY`, `CORE_EMAIL_FROM`; all security, S3, and graph properties required by `core-service/src/main/resources/application-prod.yml` |
| AI API | `AI_API_HOST=0.0.0.0`; `AI_API_PORT=8000`; `AI_CORE_SERVICE_TOKEN` equal to Core's `CORE_AI_SERVICE_TOKEN`; `AI_NEO4J_URI`, `AI_NEO4J_USERNAME`, `AI_NEO4J_PASSWORD`; AI artifact S3 configuration as required by the runtime |
| AI Worker | `AI_RABBITMQ_URL`; `AI_NEO4J_URI`, `AI_NEO4J_USERNAME`, `AI_NEO4J_PASSWORD`; `AI_SOURCE_S3_BUCKET`, `AI_ARTIFACT_S3_BUCKET`, `AWS_REGION`; model endpoint and credential variables documented in `ai-service/README.md` |

Set `CORE_SECURITY_JWT_ISSUER` and `GATEWAY_JWT_ISSUER` to the Gateway's public HTTPS origin. Set both audience variables to the same non-empty value. Set `CORE_WEB_ORIGIN` to the exact Vercel production origin. Create the Railway Gateway domain first, then the Vercel project, then set the final Vercel origin in Core and Gateway before testing authentication. Use one strong internal token for Core and AI API; do not expose it to Gateway or FE. Keep admin seed disabled outside the explicit one-time bootstrap described below; do not deploy debug documentation in production.

### One-time production admin bootstrap

The Core admin seed is disabled by default and is not created by a normal production deployment. After Core is healthy, choose an email address that has never registered with SciGraphRAG. In **Railway → production → Core → Variables**, set `CORE_ADMIN_SEED_ENABLED=true`, `CORE_ADMIN_SEED_EMAIL=<new admin email>`, `CORE_ADMIN_SEED_PASSWORD=<unique password of at least 12 characters>`, and `CORE_ADMIN_SEED_DISPLAY_NAME=<name>`. Enter the password only in Railway, never in Git, chat, or logs. Review staged changes and deploy Core. The startup runner creates an active admin with an Argon2-hashed local credential and records an audit event. Confirm the Core deployment succeeds and sign in through the FE with the new account.

After verification, set `CORE_ADMIN_SEED_ENABLED=false` and remove `CORE_ADMIN_SEED_PASSWORD` from Core Variables in the same staged changeset, then deploy again. The admin account remains in PostgreSQL. The runner never changes an existing account or resets its password; an email already belonging to a non-admin account causes Core startup to fail. If the admin account already exists and is active with a local identity, subsequent enabled starts are idempotent.

For email on Railway Hobby, Core uses the Resend HTTPS API; outbound SMTP is unavailable. The deployment uses the already verified `mail.lecta.id.vn` sending domain, shared with another project with the owner's approval. Set `CORE_EMAIL_FROM=no-reply@mail.lecta.id.vn` on Railway Core. Create a Resend API key with sending permission for this domain and enter its value only in Railway Core Variables as `CORE_RESEND_API_KEY`. Keep SMTP variables in local `.env` only; production does not need `CORE_EMAIL_HOST`, `CORE_EMAIL_PORT`, `CORE_EMAIL_USERNAME`, or `CORE_EMAIL_PASSWORD`. Deploy Core after both Resend variables are set, then test registration OTP, password reset OTP, and a project invitation using the live FE.

Core's production profile requires explicit values for `CORE_AI_CONNECT_TIMEOUT_MILLIS`, `CORE_AI_READ_TIMEOUT_MILLIS`, `CORE_GRAPH_RESULT_RETENTION`, `CORE_GRAPH_HIDDEN_MAX_HOPS`, `CORE_GRAPH_HIDDEN_MAX_PATHS`, and `CORE_GRAPH_HIDDEN_OVERVIEW_MAX_PATHS`. Start from the non-secret values in `.env.example` and review them for production. Set the entire `CORE_GRAPH_PIPELINE_CONFIG_ID`, `CORE_GRAPH_LLM_*`, and `CORE_GRAPH_EMBEDDING_*` pin set from `ai-service/README.md`; the AI services must use exactly the same model and embedding pins. Set `CORE_GOOGLE_CLIENT_ID` only to the configured Google OAuth client ID when using Google sign-in.

AI API also requires `AI_GRAPH_TRAVERSAL_MAX_HOPS`, `AI_GRAPH_TRAVERSAL_MAX_PATHS`, `AI_GRAPH_TRAVERSAL_METHOD_ID`, and `AI_GRAPH_TRAVERSAL_CANDIDATE_BUDGET`. The Compose defaults (`4`, `100`, `research-v1-bounded-v1`, `100`) are a starting point. Both AI API and Worker need the model provider variables (`AI_LLM_BASE_URL`, `AI_LLM_API_KEY`, `AI_EMBEDDING_BASE_URL`, `AI_EMBEDDING_API_KEY`) and the matching pipeline pins. AI API needs `AI_ARTIFACT_S3_BUCKET` and AWS credentials for Project chat paper context; Worker additionally needs `AI_SOURCE_S3_BUCKET`. On Railway, grant each service only the S3 access it uses.

## Vercel frontend

Import `SciGraphRAG-FE`, select Vite, build with `npm run build`, and publish `dist`. Set Node to a version satisfying `>=22.12.0`. Set `RAILWAY_GATEWAY_ORIGIN` to the Gateway's public HTTPS origin, without a path. `vercel.ts` uses it at build time for the API rewrite and SPA deep links. Leave `VITE_API_BASE_URL` unset so the FE calls its own Vercel origin. If Google sign-in is enabled, set the public `VITE_GOOGLE_CLIENT_ID` and configure the exact FE origin in Google Console.

## Continuous delivery and verification

Connect each Railway service to the release branch and enable **Wait for CI**. This waits for the GitHub Actions workflow on pushes to that branch. Vercel creates preview deployments for pull requests and a production deployment from its configured production branch; require FE CI before merging to that branch.

After deployment, verify Gateway `/actuator/health`, registration/login/refresh/logout from the Vercel origin, one Core read through Gateway, one PDF upload, and one AI Worker job. Check that Core, AI API, Worker, RabbitMQ, and Neo4j have no public domains. Keep backup and restore evidence for PostgreSQL, RabbitMQ, Neo4j, and S3 before treating the deployment as production-ready.
