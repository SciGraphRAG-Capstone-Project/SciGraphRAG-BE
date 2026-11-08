-- CORE scope no longer owns the legacy corpus, graph, topic-profile and
-- commercial/entitlement tables. Remove the empty historical structures after
-- the V202611080100 reconciliation removed the runtime topic-profile pointer.

DROP TABLE IF EXISTS corpus_snapshot_papers;
DROP TABLE IF EXISTS graph_exports;
DROP TABLE IF EXISTS curation_actions;
DROP TABLE IF EXISTS review_tasks;
DROP TABLE IF EXISTS paper_processing_versions;
DROP TABLE IF EXISTS paper_inclusion_decisions;
DROP TABLE IF EXISTS paper_validation_runs;
DROP TABLE IF EXISTS usage_events;
DROP TABLE IF EXISTS credit_ledger;
DROP TABLE IF EXISTS payment_transactions;
DROP TABLE IF EXISTS corpus_papers;
DROP TABLE IF EXISTS graph_builds;
DROP TABLE IF EXISTS ai_jobs;
DROP TABLE IF EXISTS papers;
DROP TABLE IF EXISTS corpus_snapshots;
DROP TABLE IF EXISTS corpora;
DROP TABLE IF EXISTS project_topic_profiles;
DROP TABLE IF EXISTS subscriptions;
DROP TABLE IF EXISTS plan_features;
DROP TABLE IF EXISTS plans;
DROP TABLE IF EXISTS entitlement_features;
DROP TABLE IF EXISTS credit_wallets;
DROP TABLE IF EXISTS webhook_events;
