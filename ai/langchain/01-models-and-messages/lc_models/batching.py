"""Batching and concurrency limits.

Author: Animesh Kumar Dubey

``batch``/``abatch`` run many inputs through one runnable. The default implementation runs
them concurrently (threads for ``batch``, tasks for ``abatch``); ``max_concurrency`` in the
config caps how many run at once. That cap is your first line of defence against provider
429s; the rate limiter in lesson 07 is the second.
"""

from __future__ import annotations

from collections.abc import Sequence

from langchain_core.language_models import BaseChatModel
from langchain_core.runnables import RunnableConfig


def batch_texts(model: BaseChatModel, prompts: Sequence[str], max_concurrency: int) -> list[str]:
    """Results come back in input order, whatever order they finished in."""
    config: RunnableConfig = {"max_concurrency": max_concurrency}
    return [message.text for message in model.batch(list(prompts), config=config)]


async def abatch_texts(model: BaseChatModel, prompts: Sequence[str], max_concurrency: int) -> list[str]:
    config: RunnableConfig = {"max_concurrency": max_concurrency}
    return [message.text for message in await model.abatch(list(prompts), config=config)]


def batch_as_completed_order(model: BaseChatModel, prompts: Sequence[str]) -> list[int]:
    """Indices in completion order: use this to stream results of a batch to a UI."""
    return [index for index, _ in model.batch_as_completed(list(prompts))]


def batch_keep_going(model: BaseChatModel, prompts: Sequence[str]) -> list[str]:
    """``return_exceptions=True``: one failure does not throw away the other results.

    Without it a single bad input raises and you lose (and pay for) every other result.
    """
    results = model.batch(list(prompts), return_exceptions=True)
    return [f"error: {r}" if isinstance(r, Exception) else r.text for r in results]
