"""Shared fail-closed result types for model-output validation."""

from dataclasses import dataclass


@dataclass(frozen=True, slots=True)
class ValidationFinding:
    stage: str
    item_id: str
    code: str
    message: str


@dataclass(frozen=True, slots=True)
class ValidationResult[ValidatedItem]:
    accepted: tuple[ValidatedItem, ...]
    rejected: tuple[ValidationFinding, ...]
