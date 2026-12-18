"""Lesson 07 demo: response caching, token accounting, rate limiting and a hard cost budget.

Author: Animesh Kumar Dubey

Run: ``make run L=07``. Rate limiting runs on a virtual clock, so the demo is instant.
"""

from __future__ import annotations

import logging
from typing import Any

from langchain.messages import HumanMessage
from langchain_core.caches import InMemoryCache
from langchain_core.callbacks import get_usage_metadata_callback

from lc_cost.budget import BudgetExceeded, CostBudget
from lc_cost.caching import bounded_cache, global_llm_cache
from lc_cost.rate_limit import limiter, virtual_time
from lc_cost.usage import billable, is_cache_hit
from lc_fakes import RuleChatModel, echo_responder
from lc_fakes.report import print_report


def run_demo() -> dict[str, Any]:
    # -- caching ------------------------------------------------------------------------
    cache = InMemoryCache()
    cached = RuleChatModel(responder=echo_responder, model_name="small-model", cache=cache)
    first, second = cached.invoke("refund policy?"), cached.invoke("refund policy?")
    cached.invoke([HumanMessage("refund policy?", id="msg-123")])  # message ids are not part of the key
    other_model = RuleChatModel(responder=echo_responder, model_name="large-model", cache=cache)
    other_model.invoke("refund policy?")  # different llm_string: miss
    list(cached.stream("refund policy?"))  # streaming bypasses the cache: a real call

    with global_llm_cache(InMemoryCache()):
        uses_global = RuleChatModel(responder=echo_responder)
        opted_out = RuleChatModel(responder=echo_responder, cache=False)
        for _ in range(3):
            uses_global.invoke("same question")
            opted_out.invoke("same question")

    small = bounded_cache(maxsize=2)
    evicting = RuleChatModel(responder=echo_responder, cache=small)
    for prompt in ("a", "b", "c", "a"):
        evicting.invoke(prompt)

    # -- token accounting -----------------------------------------------------------------
    nameless = RuleChatModel(responder=lambda m, k: "hi", model_name="")
    small_model = RuleChatModel(responder=echo_responder, model_name="small-model", cache=InMemoryCache())
    large_model = RuleChatModel(responder=echo_responder, model_name="large-model")
    replies = []
    with get_usage_metadata_callback() as usage:
        replies.append(small_model.invoke("summarise the refund policy"))
        replies.append(small_model.invoke("summarise the refund policy"))  # cache hit
        replies.append(large_model.invoke("draft a reply to an angry customer"))
        nameless.invoke("this call is invisible to the usage handler")

    # -- rate limiting (virtual clock) ------------------------------------------------------
    with virtual_time() as clock:
        limited = RuleChatModel(responder=echo_responder, rate_limiter=limiter(requests_per_second=2, burst=1), cache=InMemoryCache())
        timeline = []
        for prompt in ("q1", "q2", "q3", "q1"):
            limited.invoke(prompt)
            timeline.append([prompt, clock.now])

    # -- cost budget ----------------------------------------------------------------------
    budget = CostBudget(limit_usd=0.60)
    expensive = RuleChatModel(responder=echo_responder, model_name="large-model", callbacks=[budget])
    outcomes = []
    for i in range(1, 6):
        try:
            expensive.invoke(f"request number {i}: " + "context " * 40)
            outcomes.append(f"call {i}: ok")
        except BudgetExceeded as exc:
            outcomes.append(f"call {i}: refused ({exc})")
    unknown = RuleChatModel(responder=echo_responder, model_name="mystery-model", callbacks=[CostBudget(limit_usd=10)])
    try:
        unknown.invoke("hi")
        unknown_result = "ok"
    except BudgetExceeded as exc:
        unknown_result = str(exc)

    return {
        "cache_first_vs_second_text": [first.text, second.text],
        "cache_hit_usage": second.usage_metadata,
        "model_calls_with_cache": cached.calls,
        "other_model_calls": other_model.calls,
        "global_cache_calls": uses_global.calls,
        "opted_out_calls": opted_out.calls,
        "bounded_cache_calls_for_a_b_c_a": evicting.calls,
        "usage_by_model_handler": usage.usage_metadata,
        "billable_tokens_by_model": billable(replies),
        "cache_hit_flags": [is_cache_hit(r) for r in replies],
        "rate_limited_timeline_seconds": timeline,
        "rate_limiter_sleeps": len(clock.sleeps),
        "budget_outcomes": outcomes,
        "budget_spent_usd": round(budget.spent_usd, 4),
        "unknown_model": unknown_result,
    }


def main() -> None:
    # LangChain logs every exception raised in a callback (then re-raises it because the budget
    # handler sets raise_error). The refusals are already in the report, so keep stderr quiet.
    logging.getLogger("langchain_core.callbacks.manager").setLevel(logging.ERROR)
    print_report("Lesson 07: caching and cost", run_demo())


if __name__ == "__main__":
    main()
