"""STAND-IN model behaviour for lesson 02 (deterministic, offline).

Author: Animesh Kumar Dubey

Each responder plays one prompt's job so the LCEL plumbing around it can be shown and tested.
They are not LLMs: they look at the last human message and apply a fixed rule.
"""

from __future__ import annotations

from typing import Any

from langchain_core.messages import BaseMessage

from lc_fakes import last_human_text


class TransientError(RuntimeError):
    """Stands for a retryable provider failure (HTTP 429/503, timeout)."""


class PermanentError(RuntimeError):
    """Stands for a failure retrying cannot fix (HTTP 400, content policy)."""


def classify_responder(messages: list[BaseMessage], _: dict[str, Any]) -> str:
    text = last_human_text(messages).lower()
    if any(w in text for w in ("charge", "refund", "invoice", "paid")):
        return "billing"
    if any(w in text for w in ("crash", "error", "broken", "bug")):
        return "bug"
    return "other"


def summarize_responder(messages: list[BaseMessage], _: dict[str, Any]) -> str:
    words = last_human_text(messages).split()
    return " ".join(words[:6]) + ("..." if len(words) > 6 else "")


def reply_responder(messages: list[BaseMessage], _: dict[str, Any]) -> str:
    """Pretends to draft a reply; shows which system prompt (route) it was given."""
    system = next((m.text for m in messages if m.type == "system"), "")
    route = system.split(":")[0] if system else "no system prompt"
    return f"[{route}] reply to: {last_human_text(messages)}"


class Flaky:
    """Fails with ``error`` for the first ``failures`` calls, then succeeds. Counts attempts."""

    def __init__(self, failures: int, error: type[Exception] = TransientError) -> None:
        self.failures = failures
        self.error = error
        self.attempts = 0

    def __call__(self, messages: list[BaseMessage], kwargs: dict[str, Any]) -> str:
        self.attempts += 1
        if self.attempts <= self.failures:
            raise self.error(f"attempt {self.attempts} failed")
        return f"ok after {self.attempts} attempts"
