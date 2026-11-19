"""Outbound port for canonical scientific PDF parsing."""

from typing import Protocol

from scigraphrag.pipeline.source.artifact import CanonicalParseArtifact, PdfParseRequest


class DocumentParser(Protocol):
    """Parse a bounded PDF request into an immutable canonical artifact."""

    def parse(self, request: PdfParseRequest) -> CanonicalParseArtifact: ...
