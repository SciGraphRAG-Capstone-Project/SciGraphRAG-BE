"""Select the SciGraph research pipeline for immutable build configurations."""


def is_full_scigraph_pipeline(config_id: str) -> bool:
    return config_id.startswith("scigraph-v3-full") or config_id == "prod-graph-gpt6-luna-v1"
