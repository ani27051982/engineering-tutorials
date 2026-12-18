"""LLM response caching: ``InMemoryCache``, per-model vs global caches, and what the key contains.

Author: Animesh Kumar Dubey

The cache key is ``(prompt, llm_string)``: the serialised messages (message ids removed) and
the model's identifying parameters (model name, temperature, stop words, bound tools...).
Consequences worth knowing before you turn it on:

* Exact match only. One changed character, a timestamp in the system prompt, or a different
  temperature is a miss. (Semantic caches that match "similar" prompts are a different tool.)
* ``stream``/``astream`` bypass it for any model that really streams (implements ``_stream``);
  only a model without streaming falls back to ``invoke`` and so reaches the cache.
* A hit returns the stored sample. With temperature above 0 every user then gets the same
  "random" answer; that is usually what you want for cost, but it is a product decision.
* Hits are not rate-limited (the limiter runs after the lookup) and are marked with
  ``usage_metadata["total_cost"] = 0`` while keeping the original token counts.
"""

from __future__ import annotations

from collections.abc import Iterator
from contextlib import contextmanager

from langchain_core.caches import BaseCache, InMemoryCache
from langchain_core.globals import get_llm_cache, set_llm_cache


@contextmanager
def global_llm_cache(cache: BaseCache | None) -> Iterator[BaseCache | None]:
    """Install a process-wide cache for the duration of a block, then restore the previous one.

    ``set_llm_cache`` is global mutable state: set it once at application start-up, and in tests
    always restore it, or one test's cache leaks hits into the next.
    """
    previous = get_llm_cache()
    set_llm_cache(cache)
    try:
        yield cache
    finally:
        set_llm_cache(previous)


def bounded_cache(maxsize: int) -> InMemoryCache:
    """``InMemoryCache`` is unbounded by default; ``maxsize`` evicts the oldest entry first."""
    return InMemoryCache(maxsize=maxsize)
