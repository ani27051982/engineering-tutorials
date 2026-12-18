"""Token accounting with ``usage_metadata`` and ``get_usage_metadata_callback``.

Author: Animesh Kumar Dubey

Every ``AIMessage`` from a provider carries ``usage_metadata`` (``input_tokens``,
``output_tokens``, ``total_tokens``, optional details such as cached or reasoning tokens).
``get_usage_metadata_callback()`` sums it per model name across every call inside the block.

Two traps:

* The handler keys on ``response_metadata["model_name"]`` and silently skips messages without
  it (some custom integrations and fakes). Zero reported usage is a bug, not good news.
* Cache hits are counted too: the handler adds the stored token counts again. LangChain marks
  a hit with ``usage_metadata["total_cost"] == 0``; :func:`billable` uses that to separate
  "tokens served" from "tokens paid for".
"""

from __future__ import annotations

from collections.abc import Iterable

from langchain.messages import AIMessage, UsageMetadata


def is_cache_hit(message: AIMessage) -> bool:
    return (message.usage_metadata or {}).get("total_cost") == 0


def billable(messages: Iterable[AIMessage]) -> dict[str, int]:
    """Sum token usage per model, skipping cache hits."""
    totals: dict[str, int] = {}
    for message in messages:
        usage: UsageMetadata | None = message.usage_metadata
        if usage is None or is_cache_hit(message):
            continue
        model = message.response_metadata.get("model_name", "unknown")
        totals[model] = totals.get(model, 0) + usage["total_tokens"]
    return totals
