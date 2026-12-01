# Shared AWS S3 for local paper development

The local stack uses two private S3 buckets in one AWS Region:

- `S3_CORE_BUCKET`: original paper PDFs written by Core and read by the AI Worker.
- `S3_AI_BUCKET`: immutable parse, chunk, manifest, and graph-processing artifacts written and read by the AI Worker.

No browser uploads directly to S3, so the buckets do not need public access or CORS.

## One-time AWS setup

1. Choose one Region close to the team (for example `ap-southeast-1`) and create two globally unique, general-purpose S3 buckets in that Region.
2. Keep **Block all public access** enabled on both buckets.
3. Enable bucket versioning and default server-side encryption (SSE-S3 is sufficient for the shared development environment).
4. Create a dedicated IAM user for this project, with no console access. Do not reuse a personal or administrator credential.
5. Copy [`../deploy/aws/s3-developer-policy.json`](../deploy/aws/s3-developer-policy.json), replace both bucket placeholders, and attach the resulting customer-managed policy to that IAM user.
6. Create one access key for the IAM user. Store and distribute the populated `.env` through the team's approved secret-sharing channel, never Git, chat history, or email.

Because every teammate shares this development credential, every teammate has the union of Core and AI Worker permissions. Rotate the key immediately when a member leaves or if the file may have leaked. IAM Identity Center with short-lived credentials is preferable when the team is ready to stop sharing a static key.

## `.env` values

Set the same values for every teammate:

```dotenv
AWS_REGION=ap-southeast-1
AWS_ACCESS_KEY_ID=<dedicated IAM user access key>
AWS_SECRET_ACCESS_KEY=<dedicated IAM user secret>
AWS_SESSION_TOKEN=
S3_CORE_BUCKET=<globally unique core bucket name>
S3_AI_BUCKET=<globally unique AI bucket name>
CORE_S3_ENDPOINT_URL=
AI_S3_ENDPOINT_URL=
AI_SOURCE_S3_BUCKET=<same value as S3_CORE_BUCKET>
AI_ARTIFACT_S3_BUCKET=<same value as S3_AI_BUCKET>
```

`AWS_SESSION_TOKEN` stays empty for a normal IAM user access key. If temporary STS credentials are used, populate it and redistribute the file whenever the credentials expire.

## Start and verify

Run the normal stack; LocalStack is no longer part of this command:

```powershell
ai-service\.venv\Scripts\python.exe scripts\verify_aws_s3.py
docker compose config
docker compose up --build -d
docker compose ps
```

The verification command reads the untracked root `.env`, writes a small random object to each bucket, verifies its bytes, and deletes it. It never prints credentials.

Ingest one paper, then confirm that:

- the Core bucket contains the paper under its staged/final object key;
- the AI bucket receives processing artifacts after the worker handles the job;
- both buckets remain private.

An `AccessDenied` response normally means the IAM policy contains the wrong bucket ARN. A redirect or signature-region error normally means `AWS_REGION` does not match the buckets' Region. Requests going to `127.0.0.1:4566` or `localstack:4566` mean one of the endpoint variables is still populated.

## Optional LocalStack fallback

LocalStack is retained for isolated infrastructure testing. Keep the shared AWS `.env` unchanged. Create a separate local environment file with the same application settings and these S3 values:

```dotenv
AWS_REGION=us-east-1
AWS_ACCESS_KEY_ID=test
AWS_SECRET_ACCESS_KEY=test
AWS_SESSION_TOKEN=
S3_CORE_BUCKET=scigraphrag-core-local
S3_AI_BUCKET=scigraphrag-ai-local
CORE_S3_ENDPOINT_URL=http://localstack:4566
AI_S3_ENDPOINT_URL=http://localstack:4566
```

Start it with `docker compose --env-file .env.local-s3 --profile local-s3 up --build -d`. The local file must also contain the regular application settings from `.env`.
