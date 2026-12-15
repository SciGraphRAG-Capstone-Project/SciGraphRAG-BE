# SciGraph V2 integration status

The new algorithm is selected only when the immutable build manifest and AI worker both use a
`pipelineConfigId` beginning with `scigraph-v2-`. Core still owns Project/Paper authorization,
PDF ingestion, build history, activation and the public API. Existing `research-v1-*` builds use
their original extraction and query paths.

## Implemented in this working tree

- K0-K2 adapt the verified Paper chunk artifacts already produced by the product. K3 requests
  schemaless mentions; K4 requests explicit binary relations and resolves prior-name pronouns in
  the same model call. Checkpoints are keyed by manifest, chunk and prompt contract.
- K5 merges exact normalized names across the selected Papers and unambiguous short names within
  one Paper. K6 groups duplicate relations by subject, normalized predicate and object while
  retaining each exact source quote. The product's ontology snapshot stays in the manifest for
  history but does not constrain the new extraction path; no Judge call is made.
- K7 persists Triple Context, Entity Profile, Entity Name and Chunk Text vectors, with pinned
  model/revision metadata, Neo4j vector indexes and a completeness gate in the atomic import.
- Q2/Q3 validate LINEAR, VERIFY, PARALLEL_COMPARE and CONVERGING plans, including branch shape,
  variable references, unsupported target constraints and one bounded plan repair. Q4 ranks
  endpoints of the most similar Triple Context claims, then falls back to Entity Name matching.
  Q5 matches predicates semantically within the active build. Q6 traverses each branch within
  Project/build scope. Q7 scores paths with flow, triple and chunk similarity, then computes
  verification, comparison or converging answers from the selected paths. Q8 produces cited
  answers; one Claim-only Q8b recovery is possible when the first answer is `unknown`.

## Remaining differences from the research implementation

This is an incremental integration, not full K0-K8/Q0-Q9 parity. The product still uses its
Docling chunker rather than SciGraph's sentence/semantic chunking. The current K3/K4 prompt
contracts are simplified for the product provider and have not been validated against the
research repo's Qwen prompts; the default `.env.example` still pins a Llama model. K3 recall rules,
K5 cosine synonym edges, spaCy lemma predicate keys, vector reuse/stale lifecycle, and several K8
validation rules are not yet ported. Q4 and Q5 currently calculate cosine over scoped vectors rather
than using SciGraph's ANN candidate generation and cache. The online plan validation and branch
computation implement the main four shapes but do not yet reproduce every research Q3/Q7 rule or
trace field. The real Neo4j tests use fake LLM and embedding providers; actual PDF parsing,
provider output and research benchmark accuracy have not been verified. Keep V2 opt-in until these
differences are resolved.

## Repeatable checks

From `ai-service`, with Python 3.12 and dependencies installed:

```powershell
uv sync --locked --all-groups
uvx ruff check src tests
uvx ruff format --check src tests
python -m mypy src
python -m pytest -q -m 'not integration and not slow and not external' --no-cov
```

For the Neo4j checks, start a disposable Neo4j 5.26 container, set `AI_GRAPH_INTEGRATION=1`,
`AI_NEO4J_URI`, `AI_NEO4J_USERNAME` and `AI_NEO4J_PASSWORD`, then run:

```powershell
python -m pytest -q tests/integration/test_graph_build_use_case_real_neo4j.py tests/integration/test_graph_runtime_infrastructure.py tests/integration/test_scigraph_v2_real_neo4j.py tests/integration/test_scigraph_v2_qa_real_neo4j.py --no-cov
```

The V2 integration test checks atomic import, idempotency, all four vector families, scoped
Claim evidence, exact/fuzzy root retrieval and Q8b Claim recovery against real Neo4j. The QA
integration cases exercise VERIFY, PARALLEL_COMPARE and CONVERGING with sourced answers. They use
fake LLM and embedding providers, so they do not verify provider behavior or PDF parsing.
