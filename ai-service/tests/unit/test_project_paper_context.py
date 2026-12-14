import pytest

from scigraphrag.application.use_cases.project_paper_context import prepare_project_papers
from scigraphrag.pipeline.source.artifact import JsonObject


class FakeArtifacts:
    def __init__(self) -> None:
        self.calls: list[tuple[str, str]] = []

    def get_json_verified(self, key: str, expected_sha256: str) -> JsonObject:
        self.calls.append((key, expected_sha256))
        return {
            "chunks": [
                {
                    "text": "Community-GraphRAG requires the largest storage footprint.",
                    "pageNumbers": [6],
                    "sectionPath": ["Storage"],
                },
                {
                    "text": "A separate unrelated observation.",
                    "pageNumbers": [7],
                    "sectionPath": [],
                },
            ]
        }


@pytest.mark.unit
def test_project_context_exposes_all_papers_but_only_matching_verified_excerpts() -> None:
    used = "10000000-0000-4000-8000-000000000020"
    unused = "10000000-0000-4000-8000-000000000021"
    context: JsonObject = {
        "projectName": "GraphRAG",
        "papers": [
            {"paperId": used, "title": "Used paper", "inActiveBuild": True},
            {
                "paperId": unused,
                "title": "Unused paper",
                "inActiveBuild": False,
                "chunkArtifactKey": "projects/paper/chunk-artifact.json",
                "chunkArtifactSha256": "a" * 64,
            },
        ],
    }
    artifacts = FakeArtifacts()

    public, excerpts = prepare_project_papers(context, "storage footprint", artifacts)

    assert len(public["papers"]) == 2
    assert public["papers"][1]["inActiveBuild"] is False
    assert "chunkArtifactKey" not in public["papers"][1]
    assert excerpts == [
        {
            "paperId": unused,
            "title": "Unused paper",
            "page": 6,
            "section": "Storage",
            "text": "Community-GraphRAG requires the largest storage footprint.",
        }
    ]
    assert artifacts.calls == [("projects/paper/chunk-artifact.json", "a" * 64)]


@pytest.mark.unit
def test_project_context_without_processed_artifacts_still_lists_paper_metadata() -> None:
    context: JsonObject = {
        "papers": [{"paperId": "paper-1", "title": "Metadata only", "inActiveBuild": False}]
    }
    public, excerpts = prepare_project_papers(context, "Which paper is unused?", None)
    assert public["papers"] == context["papers"]
    assert excerpts == []


@pytest.mark.unit
def test_cross_language_question_receives_verified_introduction() -> None:
    context: JsonObject = {
        "papers": [
            {
                "paperId": "paper-1",
                "title": "A study",
                "inActiveBuild": False,
                "chunkArtifactKey": "chunk.json",
                "chunkArtifactSha256": "a" * 64,
            }
        ]
    }
    _, excerpts = prepare_project_papers(context, "Nghiên cứu này nói về điều gì?", FakeArtifacts())
    assert len(excerpts) == 1
    assert excerpts[0]["paperId"] == "paper-1"
    assert "Community-GraphRAG" in excerpts[0]["text"]
