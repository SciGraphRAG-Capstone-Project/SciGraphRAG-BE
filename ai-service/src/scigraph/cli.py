"""Command line interface (spec section 11)."""

from __future__ import annotations

import argparse
import json
import sys
import time
from pathlib import Path
from typing import Any

from scigraph.config import load_config


def _parse_overrides(pairs: list[str] | None) -> dict[str, Any]:
    overrides: dict[str, Any] = {}
    for pair in pairs or []:
        if "=" not in pair:
            raise SystemExit(f"--set expects key=value, got {pair!r}")
        key, value = pair.split("=", 1)
        try:
            overrides[key] = json.loads(value)
        except json.JSONDecodeError:
            overrides[key] = value
    return overrides


def _print_summary(title: str, payload: dict[str, Any], started: float) -> None:
    payload = {**payload, "elapsed_seconds": round(time.perf_counter() - started, 2)}
    print(f"== {title}")
    print(json.dumps(payload, ensure_ascii=False, indent=2, sort_keys=True))


def _checked_artifact(title: str, path: str, started: float):
    """Load an artifact with checks V01-V14 (spec K8.2). On failure print the summary of the
    failed checks and return (None, 2): no command goes on with a broken artifact."""
    from scigraph.io.artifact import ArtifactInvalid, load_artifact

    try:
        return load_artifact(Path(path)), 0
    except ArtifactInvalid as exc:
        by_code: dict[str, int] = {}
        for issue in exc.issues:
            by_code[issue.code] = by_code.get(issue.code, 0) + 1
        _print_summary(
            title,
            {
                "status": "CHECKS_FAILED",
                "artifact": str(path),
                "failures_by_check": by_code,
                "first_failures": [str(i) for i in exc.issues[:50]],
            },
            started,
        )
        return None, 2


def _artifact_summary(artifact) -> dict[str, Any]:
    return {
        "counts": artifact.summaries["counts"],
        "errors_by_code": artifact.summaries["errors_by_code"],
    }


def _encoder(config):
    from scigraph.embed.encoder import load_encoder

    e = config.embedding
    return load_encoder(
        e.model,
        e.revision,
        device=e.device,
        batch_size=e.batch_size,
        normalize=e.normalize,
        max_tokens=e.max_tokens,
    )


def cmd_stats_e0(args: argparse.Namespace) -> int:
    from scigraph.stats.e0 import run_e0

    started = time.perf_counter()
    config = load_config(Path(args.config), _parse_overrides(args.set))
    out = (
        Path(args.out)
        if args.out
        else Path("artifacts") / "e0" / config.data.dataset / "e0_stats.json"
    )
    report = run_e0(config, encoder=_encoder(config), out_path=out)
    c = report["chunking"]
    summary = {
        "out": str(out),
        "records": report["records"],
        "sources": report["sources"],
        "sentences": report["sentences"],
        "chunks": c["chunks"],
        "chunks_per_source_mean": round(c["chunks_per_source_mean"], 4),
        "share_sources_with_2plus_chunks": round(c["share_sources_with_2plus_chunks"], 4),
        "share_chunks_over_max_tokens": round(c["share_chunks_over_max_tokens"], 4),
    }
    _print_summary("stats-e0", summary, started)
    return 0


def cmd_build(args: argparse.Namespace) -> int:
    from scigraph.build import BuildStopped, build
    from scigraph.predicate_keys import PredicateKeyError

    started = time.perf_counter()
    config = load_config(Path(args.config), _parse_overrides(args.set))
    try:
        outcome = build(config, force=args.force)
    except PredicateKeyError as exc:  # D-ENV-1: no predicate_key without the spaCy container
        _print_summary("build", {"status": "PREDICATE_KEYS_FAILED", "reason": str(exc)}, started)
        return 2
    except BuildStopped as exc:
        _print_summary("build", {"status": exc.code, "reason": str(exc)}, started)
        return 2
    if outcome.skipped:
        _print_summary(
            "build",
            {
                "status": "SKIPPED_EXISTING",
                "output_dir": str(outcome.output_dir),
                "config_hash": outcome.config_hash,
            },
            started,
        )
        return 0
    summary = {
        "status": "OK" if outcome.ok else "CHECKS_FAILED",
        "run_id": outcome.run_id,
        "output_dir": str(outcome.output_dir),
        "kg_hash": outcome.kg_hash,
        "counts": outcome.summaries.get("counts"),
        "pronoun_summary": outcome.summaries.get("pronoun_summary"),
        "resolution_summary": outcome.summaries.get("resolution_summary"),
        "synonym_summary": outcome.summaries.get("synonym_summary"),
        "embedding_summary": outcome.summaries.get("embedding_summary"),
        "llm_summary": outcome.summaries.get("llm_summary"),
        "errors_by_code": outcome.summaries.get("errors_by_code"),
        "timings": outcome.timings,
        "check_failures": [str(i) for i in outcome.issues[:50]],
    }
    _print_summary("build", summary, started)
    return 0 if outcome.ok else 2


def cmd_validate(args: argparse.Namespace) -> int:
    started = time.perf_counter()
    artifact, code = _checked_artifact("validate", args.artifact, started)
    if artifact is None:
        return code
    _print_summary(
        "validate", {"status": "OK", "checks": "V01-V14", **_artifact_summary(artifact)}, started
    )
    return 0


def _store(args: argparse.Namespace):
    from scigraph.graph.neo4j_store import Neo4jStore

    config = load_config(Path(args.config), _parse_overrides(args.set))
    return Neo4jStore.connect(
        config.neo4j,
        uri=args.uri,
        database=args.database,
        env_file=Path(args.env_file),
        create_database=getattr(args, "create_database", False),
    )


def cmd_import_neo4j(args: argparse.Namespace) -> int:
    from scigraph.graph.neo4j_store import Neo4jStoreError

    started = time.perf_counter()
    artifact, code = _checked_artifact("import-neo4j", args.artifact, started)
    if artifact is None:  # V01-V14 must pass before any write (spec K8.2)
        return code
    store = _store(args)
    try:
        written = store.import_artifact(artifact, allow_mixed=args.allow_mixed)
        problems = [] if args.allow_mixed else store.verify_import(artifact)
    except Neo4jStoreError as exc:
        _print_summary("import-neo4j", {"status": "REFUSED", "reason": str(exc)}, started)
        return 2
    finally:
        store.close()
    _print_summary(
        "import-neo4j",
        {
            "status": "OK" if not problems else "CHECK_FAILED",
            "database": store.database,
            "written": written,
            "post_import_problems": problems,
            **_artifact_summary(artifact),
        },
        started,
    )
    return 0 if not problems else 2


def cmd_index_vectors(args: argparse.Namespace) -> int:
    started = time.perf_counter()
    artifact, code = _checked_artifact("index-vectors", args.artifact, started)
    if artifact is None:
        return code
    store = _store(args)
    try:
        written = store.write_vectors(artifact)
        store.create_vector_indexes(int(artifact.vectors.shape[1]))
        problems = store.verify_vectors()
    finally:
        store.close()
    _print_summary(
        "index-vectors",
        {
            "status": "OK" if not problems else "CHECK_FAILED",
            "database": store.database,
            "vectors_written": written,
            "dimension": int(artifact.vectors.shape[1]),
            "problems": problems,
            **_artifact_summary(artifact),
        },
        started,
    )
    return 0 if not problems else 2


def cmd_stats_kg(args: argparse.Namespace) -> int:
    from scigraph.io.artifact import write_json_atomic, write_jsonl_atomic
    from scigraph.stats.kg_stats import kg_statistics, pronoun_sample

    started = time.perf_counter()
    artifact, code = _checked_artifact("stats-kg", args.artifact, started)
    if artifact is None:
        return code
    stats = kg_statistics(artifact)
    out = Path(args.out) if args.out else Path(args.artifact) / "kg_stats.json"
    write_json_atomic(out, stats, pretty=True)
    extra: dict[str, Any] = {}
    if args.sample_pronouns > 0:
        rows = pronoun_sample(artifact, args.sample_pronouns, args.seed)
        sample_path = out.parent / "pronoun_sample.jsonl"
        write_jsonl_atomic(sample_path, rows)
        extra = {"pronoun_sample": str(sample_path), "pronoun_sample_rows": len(rows)}
    _print_summary(
        "stats-kg",
        {
            "out": str(out),
            **extra,
            **{k: v for k, v in stats.items() if k != "component_size_histogram"},
            **_artifact_summary(artifact),
        },
        started,
    )
    return 0


def cmd_export_pathrag(args: argparse.Namespace) -> int:
    from scigraph.config import Config
    from scigraph.graph.pathrag_export import export_pathrag

    started = time.perf_counter()
    artifact, code = _checked_artifact("export-pathrag", args.artifact, started)
    if artifact is None:
        return code
    config = Config.model_validate(artifact.run_config.get("config", {}))
    manifest = export_pathrag(artifact, Path(args.out), encoder=_encoder(config))
    _print_summary(
        "export-pathrag",
        {
            "out": args.out,
            **{k: v for k, v in manifest.items() if k != "files"},
            **_artifact_summary(artifact),
        },
        started,
    )
    return 0


# --- Online flow (docs/SciGraph_Online_Spec_files) -------------------------------------------
def _online_config(args: argparse.Namespace):
    from scigraph.online.config import load_online_config

    return load_online_config(
        Path(args.config),
        _parse_overrides(args.set),
        split=getattr(args, "split", None),
        variant=getattr(args, "variant", None),
    )


def _online_gateway(config, args: argparse.Namespace):
    if config.kg.vector_backend != "neo4j":
        return None
    from scigraph.graph.neo4j_store import Neo4jStore, Neo4jStoreError
    from scigraph.online.config import OnlineStop
    from scigraph.online.vectors import StoreGateway

    try:
        store = Neo4jStore.connect(config.neo4j, env_file=Path(args.env_file))
    except (Neo4jStoreError, Exception) as exc:  # driver errors are not one class
        raise OnlineStop("NEO4J_UNAVAILABLE", f"{type(exc).__name__}: {exc}") from exc
    return StoreGateway(store)


def cmd_online_check_scope(args: argparse.Namespace) -> int:
    from scigraph.online.config import OnlineStop, prepare_run
    from scigraph.online.scope import load_scope

    started = time.perf_counter()
    try:
        config = _online_config(args)
        payload = prepare_run(config)
        scope = load_scope(config, gateway=_online_gateway(config, args))
    except OnlineStop as exc:
        _print_summary("online-check-scope", {"status": exc.code, "error": exc.message}, started)
        return 2
    _print_summary(
        "online-check-scope",
        {"status": "OK", "run_id": payload["run_id"], **scope.report},
        started,
    )
    return 0


def cmd_online_run(args: argparse.Namespace) -> int:
    from scigraph.online.config import OnlineStop
    from scigraph.online.pipeline import run_online

    started = time.perf_counter()
    try:
        config = _online_config(args)
        summary = run_online(config, force=args.force, gateway=_online_gateway(config, args))
    except OnlineStop as exc:
        _print_summary("online-run", {"status": exc.code, "error": exc.message}, started)
        return 2
    _print_summary("online-run", {"status": "OK", **summary}, started)
    return 0


def cmd_eval(args: argparse.Namespace) -> int:
    from scigraph.eval.report import evaluate_run

    started = time.perf_counter()
    report = evaluate_run(Path(args.run), Path(args.gold))
    _print_summary("eval", {"out": str(Path(args.run) / "eval"), **report["overall"]}, started)
    return 0


def cmd_eval_compare(args: argparse.Namespace) -> int:
    from scigraph.eval.compare import CompareRefused, compare_runs

    started = time.perf_counter()
    try:
        result = compare_runs([Path(r) for r in args.runs], Path(args.gold), out=args.out)
    except CompareRefused as exc:
        _print_summary("eval-compare", {"status": "REFUSED", "error": str(exc)}, started)
        return 2
    _print_summary("eval-compare", result, started)
    return 0


def cmd_error_sample(args: argparse.Namespace) -> int:
    from scigraph.eval.error_sample import error_sample

    started = time.perf_counter()
    result = error_sample(
        Path(args.run), Path(args.gold), n=args.n, seed=args.seed, other=args.compare_with
    )
    _print_summary("error-sample", result, started)
    return 0


def cmd_pathrag_original_run(args: argparse.Namespace) -> int:
    from scigraph.baselines.pathrag_original import (
        PathRAGStop,
        load_pathrag_config,
        run_pathrag_original,
    )

    started = time.perf_counter()
    try:
        config = load_pathrag_config(
            Path(args.config), _parse_overrides(args.set), split=args.split
        )
        summary = run_pathrag_original(config, force=args.force)
    except PathRAGStop as exc:
        _print_summary("pathrag-original-run", {"status": exc.code, "error": exc.message}, started)
        return 2
    _print_summary("pathrag-original-run", {"status": "OK", **summary}, started)
    return 0


def cmd_make_split(args: argparse.Namespace) -> int:
    from scigraph.eval.split import make_split, read_questions
    from scigraph.io.artifact import read_jsonl, write_json_atomic

    started = time.perf_counter()
    split = make_split(
        read_questions(Path(args.questions)),
        read_jsonl(Path(args.gold)),
        dev=args.dev,
        test=args.test,
        seed=args.seed,
    )
    write_json_atomic(Path(args.out), split, pretty=True)
    summary = {"out": args.out, "dev": len(split["dev"]), "test": len(split["test"])}
    _print_summary("make-split", {**summary, "counts_by_type": split["counts_by_type"]}, started)
    return 0


# --- spec 11: PathRAG evaluation protocol on long answers -------------------------------------
def cmd_sg_long_answer(args: argparse.Namespace) -> int:
    from scigraph.eval.pathrag_protocol import sg_long_answer

    started = time.perf_counter()
    result = sg_long_answer(
        Path(args.run), Path(args.out), split_file=args.split_file, split=args.split,
        model=args.model, base_url=args.ollama, cache_dir=Path(args.cache_dir), limit=args.limit,
    )  # fmt: skip
    _print_summary("sg-long-answer", result, started)
    return 1 if result["failed"] else 0  # D-S11-RUN-1: rerun the same command


def cmd_pathrag_long_collect(args: argparse.Namespace) -> int:
    from scigraph.eval.pathrag_protocol import pathrag_long_collect

    started = time.perf_counter()
    _print_summary("pathrag-long-collect", pathrag_long_collect(Path(args.run), Path(args.out)), started)
    return 0


def cmd_extract_short(args: argparse.Namespace) -> int:
    from scigraph.eval.pathrag_protocol import extract_short

    started = time.perf_counter()
    result = extract_short(
        Path(args.long), Path(args.questions), model=args.model, base_url=args.ollama,
        cache_dir=Path(args.cache_dir),
    )  # fmt: skip
    _print_summary("extract-short", result, started)
    return 1 if result["failed"] else 0  # D-S11-RUN-1: rerun the same command


def cmd_judge_pairwise(args: argparse.Namespace) -> int:
    from scigraph.eval.pathrag_protocol import (
        JudgeClient, judge_pairwise, load_gold, load_questions, split_ids, stratified_sample,
    )  # fmt: skip

    started = time.perf_counter()
    ids = split_ids(args.split_file, args.split)
    if args.sample and ids is None:  # whole question file (D-S11-9)
        ids = list(load_questions(Path(args.questions)))
    if args.sample:
        ids = stratified_sample(ids, load_gold(Path(args.gold)), args.sample)
    judge = JudgeClient(
        args.judge, base_url=args.ollama, think=None if args.think == "none" else args.think,
        num_ctx=args.num_ctx, json_format=not args.no_json, cache_dir=Path(args.cache_dir),
    )  # fmt: skip
    result = judge_pairwise(
        Path(args.pathrag), Path(args.sg), Path(args.out), Path(args.questions), judge,
        tag=args.tag, ids=ids,
    )  # fmt: skip
    _print_summary("judge-pairwise", result, started)
    return 1 if result["failed"] else 0  # D-S11-RUN-1: rerun the same command


def cmd_eval_dual(args: argparse.Namespace) -> int:
    from scigraph.eval.pathrag_protocol import eval_dual

    started = time.perf_counter()
    result = eval_dual(
        Path(args.pathrag), Path(args.sg), Path(args.gold), Path(args.out),
        split_file=args.split_file, split=args.split, judge_main=args.judge_main,
        judge_check=args.judge_check or None,
        em_runs={"pathrag": args.em_pathrag_run, "sg_v2": args.em_sg_run},
        with_em=not args.no_em,
    )  # fmt: skip
    _print_summary("eval-dual", result, started)
    return 0


def _add_spec11_parsers(sub) -> None:
    ollama = "http://localhost:11434"
    sl = sub.add_parser("sg-long-answer", help="spec 11: SciGraph_V2 long answer from a V2 run")
    sl.add_argument("--run", required=True, help="V2 run, e.g. runs/final1000-q8b")
    sl.add_argument("--out", required=True)
    sl.add_argument("--split-file")
    sl.add_argument("--split", choices=["dev", "test"])
    sl.add_argument("--limit", type=int)
    sl.add_argument("--model", default="qwen3.5:9b")
    sl.add_argument("--ollama", default=ollama)
    sl.add_argument("--cache-dir", default="artifacts/_llm_cache_long_v1")
    sl.set_defaults(func=cmd_sg_long_answer)

    pc = sub.add_parser("pathrag-long-collect", help="spec 11: check + copy a PathRAG default run")
    pc.add_argument("--run", required=True, help="run_pathrag_A.py --answer-style default output")
    pc.add_argument("--out", required=True)
    pc.set_defaults(func=cmd_pathrag_long_collect)

    ex = sub.add_parser("extract-short", help="spec 11: short answer from the long answer (EM/F1)")
    ex.add_argument("--long", required=True, help="folder with results_long.jsonl")
    ex.add_argument("--questions", required=True)
    ex.add_argument("--model", default="qwen3.5:9b")
    ex.add_argument("--ollama", default=ollama)
    ex.add_argument("--cache-dir", default="artifacts/_llm_cache_extract_v1")
    ex.set_defaults(func=cmd_extract_short)

    jp = sub.add_parser("judge-pairwise", help="spec 11: PathRAG pairwise judge, both orders")
    jp.add_argument("--pathrag", required=True)
    jp.add_argument("--sg", required=True)
    jp.add_argument("--out", required=True)
    jp.add_argument("--questions", required=True)
    jp.add_argument("--gold", help="needed with --sample (stratified by question_type)")
    jp.add_argument("--split-file")
    jp.add_argument("--split", choices=["dev", "test"])
    jp.add_argument("--sample", type=int, help="stratified sample of N questions, seed 42")
    jp.add_argument("--judge", default="gpt-oss:20b")
    jp.add_argument("--think", default="low", help="low | medium | high | none (gemma3: none)")
    jp.add_argument("--num-ctx", type=int, default=8192)
    jp.add_argument("--no-json", action="store_true", help="do not send format=json")
    jp.add_argument("--tag", required=True, help="file name tag, e.g. gptoss / gemma3")
    jp.add_argument("--ollama", default=ollama)
    jp.add_argument("--cache-dir", default="artifacts/_judge_cache")
    jp.set_defaults(func=cmd_judge_pairwise)

    ed = sub.add_parser("eval-dual", help="spec 11: win rate + EM/F1 report")
    ed.add_argument("--pathrag", required=True)
    ed.add_argument("--sg", required=True)
    ed.add_argument("--gold", required=True)
    ed.add_argument("--out", required=True, help="folder with judge_<tag>.jsonl")
    ed.add_argument("--split-file")
    ed.add_argument("--split", choices=["dev", "test"])
    ed.add_argument("--judge-main", default="gptoss")
    ed.add_argument("--judge-check", default="gemma3")
    ed.add_argument("--em-pathrag-run", help="EM/F1 from qwen_answer of this short run (D-S11-8)")
    ed.add_argument("--em-sg-run", help="EM/F1 from qwen_answer of this short run (D-S11-8)")
    ed.add_argument("--no-em", action="store_true", help="PathRAG protocol only (D-S11-9)")
    ed.set_defaults(func=cmd_eval_dual)


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="scigraph", description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)

    def add_config(p: argparse.ArgumentParser) -> None:
        p.add_argument("--config", default="configs/default.yaml")
        p.add_argument(
            "--set",
            action="append",
            metavar="KEY=VALUE",
            help="override a config value, e.g. --set data.limit=50",
        )

    b = sub.add_parser("build", help="K0-K8: build and check the KG artifact (no Neo4j)")
    add_config(b)
    b.add_argument("--force", action="store_true", help="rebuild even if the artifact exists")
    b.set_defaults(func=cmd_build)

    v = sub.add_parser("validate", help="run checks V01-V14 on an artifact")
    v.add_argument("--artifact", required=True)
    v.set_defaults(func=cmd_validate)

    def add_neo4j(p: argparse.ArgumentParser) -> None:
        add_config(p)
        p.add_argument("--artifact", required=True)
        p.add_argument("--uri", help="default: neo4j.uri from the config")
        p.add_argument("--database", help="default: neo4j.database from the config")
        p.add_argument("--env-file", default=".env", help="fallback for user/password variables")

    imp = sub.add_parser("import-neo4j", help="K8.3: import nodes and edges into Neo4j")
    add_neo4j(imp)
    imp.add_argument(
        "--allow-mixed",
        action="store_true",
        help="allow a database that already holds another run (not for experiments)",
    )
    imp.add_argument(
        "--create-database",
        action="store_true",
        help="CREATE DATABASE IF NOT EXISTS first (Neo4j Enterprise)",
    )
    imp.set_defaults(func=cmd_import_neo4j)

    vec = sub.add_parser("index-vectors", help="write vectors and create the vector indexes")
    add_neo4j(vec)
    vec.set_defaults(func=cmd_index_vectors)

    e0 = sub.add_parser("stats-e0", help="E0: source lengths and chunk counts, no LLM")
    add_config(e0)
    e0.add_argument("--out")
    e0.set_defaults(func=cmd_stats_e0)

    kg = sub.add_parser("stats-kg", help="KG fragmentation and resolution statistics")
    kg.add_argument("--artifact", required=True)
    kg.add_argument("--out", help="default: <artifact>/kg_stats.json")
    kg.add_argument(
        "--sample-pronouns",
        type=int,
        default=0,
        metavar="N",
        help="also write pronoun_sample.jsonl: N random relations with a replaced pronoun",
    )
    kg.add_argument("--seed", type=int, default=42)
    kg.set_defaults(func=cmd_stats_kg)

    ex = sub.add_parser("export-pathrag", help="write the KG in PathRAG's storage format")
    ex.add_argument("--artifact", required=True)
    ex.add_argument("--out", required=True)
    ex.set_defaults(func=cmd_export_pathrag)

    def add_online(p: argparse.ArgumentParser) -> None:
        p.add_argument("--config", default="configs/online_default.yaml")
        p.add_argument("--set", action="append", metavar="KEY=VALUE")
        p.add_argument("--env-file", default=".env", help="Neo4j user/password fallback")

    orun = sub.add_parser("online-run", help="Online Q0-Q9 -> runs/<run_id>")
    add_online(orun)
    orun.add_argument(
        "--variant", help="sg_triple (proposed) | sg_node (control); default: run.variant"
    )
    orun.add_argument("--split", choices=["dev", "test"])
    orun.add_argument("--force", action="store_true", help="delete earlier results and rerun")
    orun.set_defaults(func=cmd_online_run)

    ochk = sub.add_parser("online-check-scope", help="Online Q0-Q1 only")
    add_online(ochk)
    ochk.set_defaults(func=cmd_online_check_scope)

    ev = sub.add_parser("eval", help="metrics of one Online run -> runs/<id>/eval/")
    ev.add_argument("--run", required=True)
    ev.add_argument("--gold", required=True)
    ev.set_defaults(func=cmd_eval)

    ec = sub.add_parser("eval-compare", help="PathRAG / SG-node / SG-triple table + tests")
    ec.add_argument("--runs", nargs="+", required=True, help="runs in the order of the columns")
    ec.add_argument("--gold", required=True)
    ec.add_argument("--out", help="default: <first run>/compare")
    ec.set_defaults(func=cmd_eval_compare)

    pr = sub.add_parser("pathrag-original-run", help="original PathRAG on the same sources")
    pr.add_argument("--config", default="configs/pathrag_original.yaml")
    pr.add_argument("--set", action="append", metavar="KEY=VALUE")
    pr.add_argument("--split", choices=["dev", "test"])
    pr.add_argument("--force", action="store_true", help="delete earlier results and rerun")
    pr.set_defaults(func=cmd_pathrag_original_run)

    es = sub.add_parser("error-sample", help="sample wrong answers for manual labels")
    es.add_argument("--run", required=True)
    es.add_argument("--gold", required=True)
    es.add_argument("--n", type=int, default=50)
    es.add_argument("--seed", type=int, default=42)
    es.add_argument(
        "--compare-with",
        help="the other SG run (sg_node vs sg_triple): questions whose EM differs, SG-triple "
        "wins / loses",
    )
    es.set_defaults(func=cmd_error_sample)

    ms = sub.add_parser("make-split", help="stratified dev/test question lists")
    ms.add_argument("--questions", required=True)
    ms.add_argument("--gold", required=True)
    ms.add_argument("--dev", type=int, default=100)
    ms.add_argument("--test", type=int, default=500)
    ms.add_argument("--seed", type=int, default=42)
    ms.add_argument("--out", required=True)
    ms.set_defaults(func=cmd_make_split)
    _add_spec11_parsers(sub)
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    return int(args.func(args))


if __name__ == "__main__":
    sys.exit(main())
