"""Unit tests for lesson 07: caching, token accounting, rate limiting and the cost budget.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import logging

import pytest
from langchain.messages import HumanMessage
from langchain_core.caches import InMemoryCache
from langchain_core.callbacks import BaseCallbackHandler, get_usage_metadata_callback
from langchain_core.globals import get_llm_cache

from lc_cost.budget import PRICES, BudgetExceeded, CostBudget, Price
from lc_cost.caching import bounded_cache, global_llm_cache
from lc_cost.rate_limit import limiter, virtual_time
from lc_cost.usage import billable, is_cache_hit
from lc_fakes import RuleChatModel, echo_responder

pytestmark = pytest.mark.unit


@pytest.fixture(autouse=True)
def quiet_callback_errors() -> None:
    logging.getLogger("langchain_core.callbacks.manager").setLevel(logging.CRITICAL)


def test_identical_prompt_hits_the_cache() -> None:
    model = RuleChatModel(responder=echo_responder, cache=InMemoryCache())
    first, second = model.invoke("q"), model.invoke("q")
    assert model.calls == 1
    assert first.text == second.text
    assert not is_cache_hit(first) and is_cache_hit(second)


def test_cache_hit_keeps_token_counts_but_zero_cost() -> None:
    model = RuleChatModel(responder=echo_responder, cache=InMemoryCache())
    first = model.invoke("q")
    second = model.invoke("q")
    assert second.usage_metadata == {**first.usage_metadata, "total_cost": 0}  # type: ignore[dict-item]


def test_message_ids_are_not_part_of_the_key() -> None:
    model = RuleChatModel(responder=echo_responder, cache=InMemoryCache())
    model.invoke([HumanMessage("q", id="1")])
    model.invoke([HumanMessage("q", id="2")])
    assert model.calls == 1


def test_model_parameters_are_part_of_the_key() -> None:
    cache = InMemoryCache()
    a = RuleChatModel(responder=echo_responder, model_name="a", cache=cache)
    b = RuleChatModel(responder=echo_responder, model_name="b", cache=cache)
    a.invoke("q")
    b.invoke("q")
    assert (a.calls, b.calls) == (1, 1)


def test_bound_kwargs_change_the_key() -> None:
    model = RuleChatModel(responder=echo_responder, cache=InMemoryCache())
    model.invoke("q")
    model.bind(stop=["END"]).invoke("q")
    assert model.calls == 2


def test_streaming_bypasses_the_cache() -> None:
    model = RuleChatModel(responder=echo_responder, cache=InMemoryCache())
    model.invoke("q")
    assert "".join(c.text for c in model.stream("q")) == "ECHO: Q"
    assert model.calls == 2


def test_global_cache_is_used_unless_a_model_opts_out() -> None:
    with global_llm_cache(InMemoryCache()):
        shared, opted_out = RuleChatModel(responder=echo_responder), RuleChatModel(responder=echo_responder, cache=False)
        for _ in range(2):
            shared.invoke("q")
            opted_out.invoke("q")
    assert (shared.calls, opted_out.calls) == (1, 2)


def test_global_cache_is_restored() -> None:
    before = get_llm_cache()
    with global_llm_cache(InMemoryCache()):
        assert get_llm_cache() is not before
    assert get_llm_cache() is before


def test_cache_true_without_a_global_cache_is_an_error() -> None:
    with pytest.raises(ValueError, match="no cache found"):
        RuleChatModel(responder=echo_responder, cache=True).invoke("q")


def test_bounded_cache_evicts_oldest() -> None:
    model = RuleChatModel(responder=echo_responder, cache=bounded_cache(maxsize=2))
    for prompt in ("a", "b", "c", "a", "c"):
        model.invoke(prompt)
    assert model.calls == 4  # "a" was evicted by "c"; "c" is still cached


def test_usage_handler_sums_per_model() -> None:
    small = RuleChatModel(responder=lambda m, k: "one two", model_name="small-model")
    large = RuleChatModel(responder=lambda m, k: "three", model_name="large-model")
    with get_usage_metadata_callback() as usage:
        small.invoke("a b")
        small.invoke("c")
        large.invoke("d")
    assert usage.usage_metadata["small-model"] == {"input_tokens": 3, "output_tokens": 4, "total_tokens": 7}
    assert usage.usage_metadata["large-model"]["total_tokens"] == 2


def test_usage_handler_ignores_messages_without_model_name() -> None:
    with get_usage_metadata_callback() as usage:
        RuleChatModel(responder=echo_responder, model_name="").invoke("q")
    assert usage.usage_metadata == {}


def test_usage_handler_counts_cache_hits_billable_does_not() -> None:
    model = RuleChatModel(responder=lambda m, k: "x", model_name="small-model", cache=InMemoryCache())
    with get_usage_metadata_callback() as usage:
        replies = [model.invoke("q"), model.invoke("q")]
    assert usage.usage_metadata["small-model"]["total_tokens"] == 4
    assert billable(replies) == {"small-model": 2}


def test_rate_limiter_first_call_waits_and_spacing_is_exact() -> None:
    with virtual_time() as clock:
        model = RuleChatModel(responder=echo_responder, rate_limiter=limiter(requests_per_second=4, poll_s=0.05))
        times = []
        for _ in range(3):
            model.invoke("q")
            times.append(clock.now)
    assert times == [0.25, 0.5, 0.75]


def test_burst_allows_back_to_back_calls_after_idle_time() -> None:
    with virtual_time() as clock:
        bucket = limiter(requests_per_second=1, burst=3, poll_s=0.5)
        bucket.acquire()  # t=1.0, bucket refills from here
        clock.sleep(10)  # idle: credit capped at 3, not 10
        assert [bucket.acquire(blocking=False) for _ in range(4)] == [True, True, True, False]


def test_cache_hits_skip_the_rate_limiter() -> None:
    with virtual_time() as clock:
        model = RuleChatModel(responder=echo_responder, cache=InMemoryCache(), rate_limiter=limiter(requests_per_second=1))
        model.invoke("q")
        after_first = clock.now
        model.invoke("q")
    assert clock.now == after_first == 1.0


def test_budget_refuses_before_overspending() -> None:
    budget = CostBudget(limit_usd=0.01, prices={"m": Price(1.0, 1.0)}, max_output_tokens=2)
    model = RuleChatModel(responder=lambda m, k: "a b c", model_name="m", callbacks=[budget])
    model.invoke("one two")  # 2 in + 3 out = 5 tokens = 0.005
    with pytest.raises(BudgetExceeded):
        model.invoke("one two three four")  # worst case 4 + 2 = 0.006 > 0.005 left
    assert budget.calls == 1 and budget.refused == 1
    assert model.calls == 1  # the refused call never reached the model
    assert budget.spent_usd == pytest.approx(0.005)


def test_budget_does_not_charge_cache_hits() -> None:
    budget = CostBudget(limit_usd=1.0)
    model = RuleChatModel(responder=echo_responder, model_name="small-model", cache=InMemoryCache(), callbacks=[budget])
    model.invoke("q")
    spent = budget.spent_usd
    model.invoke("q")
    assert budget.spent_usd == spent and budget.calls == 1


class Refused(Exception):
    status_code = 400  # the attribute that the OpenAI and Anthropic SDK errors carry


def test_budget_releases_the_reservation_of_a_refused_call() -> None:
    budget = CostBudget(limit_usd=0.11, prices={"m": Price(1.0, 1.0)}, max_output_tokens=100)

    def responder(messages, kwargs):  # type: ignore[no-untyped-def]
        if messages[-1].text == "bad":
            raise Refused("bad request")
        return "ok"

    model = RuleChatModel(responder=responder, model_name="m", callbacks=[budget])
    with pytest.raises(Refused):
        model.invoke("bad")
    assert model.invoke("good").text == "ok"


def test_budget_fails_closed_on_unknown_models() -> None:
    model = RuleChatModel(responder=echo_responder, model_name="unpriced", callbacks=[CostBudget(limit_usd=100)])
    with pytest.raises(BudgetExceeded, match="no price configured"):
        model.invoke("q")


def test_handlers_without_raise_error_are_swallowed() -> None:
    class Silent(BaseCallbackHandler):
        def on_chat_model_start(self, *args, **kwargs):  # type: ignore[no-untyped-def]
            raise BudgetExceeded("ignored")

    model = RuleChatModel(responder=echo_responder, callbacks=[Silent()])
    assert model.invoke("q").text == "ECHO: Q"


def test_example_prices_are_positive() -> None:
    assert all(p.input_per_1k > 0 and p.output_per_1k >= p.input_per_1k for p in PRICES.values())
