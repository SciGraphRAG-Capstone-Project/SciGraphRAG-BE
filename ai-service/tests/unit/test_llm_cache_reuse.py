"""Rebuild cache hits avoid model calls and billed-token accounting."""

from scigraph.config import LLMSection
from scigraph.llm.ollama_client import OllamaClient


def test_cached_extraction_avoids_second_model_call_and_token_charge(tmp_path) -> None:
    config = LLMSection(model="test-model")
    calls = 0

    def transport(_payload, _timeout):
        nonlocal calls
        calls += 1
        return {
            "message": {"content": '{"mentions": []}'},
            "prompt_eval_count": 10,
            "eval_count": 3,
        }

    arguments = {
        "stage": "k3_ner",
        "chunk_id": "chunk-1",
        "prompt_version": "k3-test",
        "system": "Extract entities",
        "user": "Example paper",
        "validate": lambda value: value,
    }
    first = OllamaClient(config, cache_dir=tmp_path, transport=transport)
    second = OllamaClient(config, cache_dir=tmp_path, transport=transport)

    assert first.call_json(**arguments).ok
    assert second.call_json(**arguments).ok
    assert calls == 1
    assert first.summary()["prompt_tokens"] == 10
    assert first.summary()["output_tokens"] == 3
    assert second.summary()["cache_hits"] == 1
    assert second.summary()["prompt_tokens"] == 0
    assert second.summary()["output_tokens"] == 0
