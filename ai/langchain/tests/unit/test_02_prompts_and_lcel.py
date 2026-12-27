"""Unit tests for lesson 02: prompt templates and LCEL composition.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest
from langchain.messages import AIMessage, HumanMessage
from langchain_core.runnables import RunnableParallel, RunnableSequence

from lc_fakes import RuleChatModel, echo_responder
from lc_lcel.fakes import Flaky, PermanentError, TransientError, classify_responder, reply_responder, summarize_responder
from lc_lcel.lcel import (
    branch_chain,
    parallel_fan_out,
    reply_chain,
    switchable_model,
    tenant_greeting,
    triage_chain,
    with_backup,
    with_retries,
)
from lc_lcel.prompts import few_shot_classifier_prompt, json_example_prompt_fstring, json_example_prompt_mustache, support_prompt

pytestmark = pytest.mark.unit


def classifier() -> RuleChatModel:
    return RuleChatModel(responder=classify_responder, model_name="classifier")


def summarizer() -> RuleChatModel:
    return RuleChatModel(responder=summarize_responder, model_name="summarizer")


def writer() -> RuleChatModel:
    return RuleChatModel(responder=reply_responder, model_name="writer")


def test_partial_removes_company_from_required_inputs() -> None:
    prompt = support_prompt()
    assert sorted(prompt.input_variables) == ["question", "tone"]
    assert prompt.optional_variables == ["history"]


def test_history_placeholder_is_optional_and_spliced_in_order() -> None:
    prompt = support_prompt()
    assert len(prompt.invoke({"tone": "calm", "question": "q"}).to_messages()) == 2
    history = [HumanMessage("h1"), AIMessage("a1")]
    rendered = prompt.invoke({"tone": "calm", "question": "q", "history": history}).to_messages()
    assert [m.type for m in rendered] == ["system", "human", "ai", "human"]


def test_missing_variable_fails_before_the_model_is_called() -> None:
    model = RuleChatModel(responder=echo_responder)
    with pytest.raises(KeyError, match="missing variables"):
        (support_prompt() | model).invoke({"question": "q"})
    assert model.calls == 0


def test_fstring_needs_doubled_braces_mustache_does_not() -> None:
    expected = 'Reply as JSON like {"category": "billing"}. Ticket: T'
    assert json_example_prompt_fstring().invoke({"ticket": "T"}).to_messages()[0].text == expected
    assert json_example_prompt_mustache().invoke({"ticket": "T"}).to_messages()[0].text == expected
    assert json_example_prompt_mustache().input_variables == ["ticket"]


def test_few_shot_examples_render_as_message_pairs() -> None:
    messages = few_shot_classifier_prompt().invoke({"ticket": "x"}).to_messages()
    assert [m.type for m in messages] == ["system", "human", "ai", "human", "ai", "human"]


def test_pipe_builds_a_sequence_and_dict_builds_a_parallel() -> None:
    chain = triage_chain(classifier(), summarizer())
    assert isinstance(chain.bound, RunnableSequence)  # type: ignore[attr-defined]
    assert isinstance(chain.bound.last, RunnableParallel)  # type: ignore[attr-defined]


def test_triage_normalises_then_classifies_and_summarises() -> None:
    result = triage_chain(classifier(), summarizer()).invoke({"ticket": "  my   app   crashes  on start  "})
    assert result == {"ticket": "my app crashes on start", "category": "bug", "summary": "my app crashes on start"}


def test_parallel_branches_each_call_their_model_once() -> None:
    c, s = classifier(), summarizer()
    triage_chain(c, s).invoke({"ticket": "refund please"})
    assert (c.calls, s.calls) == (1, 1)


@pytest.mark.parametrize(
    ("ticket", "route"),
    [("I was charged twice", "billing"), ("It crashes", "bug"), ("Hello", "general")],
)
def test_routing_function_and_runnable_branch_agree(ticket: str, route: str) -> None:
    routed = reply_chain(classifier(), summarizer(), writer()).invoke({"ticket": ticket})
    branched = branch_chain(writer()).invoke({"ticket": ticket, "category": routed["category"]})
    assert routed["reply"] == branched == f"[{route}] reply to: {ticket}"


def test_retry_recovers_from_transient_errors() -> None:
    flaky = Flaky(failures=2)
    assert with_retries(RuleChatModel(responder=flaky), backoff=False).invoke("q").text == "ok after 3 attempts"
    assert flaky.attempts == 3


def test_retry_gives_up_after_the_attempt_limit() -> None:
    flaky = Flaky(failures=5)
    with pytest.raises(TransientError):
        with_retries(RuleChatModel(responder=flaky), backoff=False, attempts=3).invoke("q")
    assert flaky.attempts == 3


def test_permanent_errors_are_not_retried() -> None:
    permanent = Flaky(failures=5, error=PermanentError)
    with pytest.raises(PermanentError):
        with_retries(RuleChatModel(responder=permanent), backoff=False).invoke("q")
    assert permanent.attempts == 1


def test_fallback_runs_after_primary_retries_are_exhausted() -> None:
    down = Flaky(failures=99)
    backup = RuleChatModel(responder=lambda m, k: "backup")
    assert with_backup(RuleChatModel(responder=down), backup, backoff=False).invoke("q").text == "backup"
    assert down.attempts == 3
    assert backup.calls == 1


def test_fallback_does_not_hide_permanent_errors() -> None:
    permanent = Flaky(failures=99, error=PermanentError)
    backup = RuleChatModel(responder=lambda m, k: "backup")
    with pytest.raises(PermanentError):
        with_backup(RuleChatModel(responder=permanent), backup, backoff=False).invoke("q")
    assert backup.calls == 0


def test_config_metadata_reaches_a_lambda() -> None:
    assert tenant_greeting().invoke({"name": "Ada"}, config={"metadata": {"tenant": "t9"}}) == "Hello Ada from tenant t9"
    assert tenant_greeting().invoke({"name": "Ada"}) == "Hello Ada from tenant unknown"


def test_configurable_alternative_switches_model_per_call() -> None:
    default, backup = RuleChatModel(responder=lambda m, k: "default"), RuleChatModel(responder=lambda m, k: "backup")
    switch = switchable_model(default, backup=backup)
    assert switch.invoke("q").text == "default"
    assert switch.with_config(configurable={"llm": "backup"}).invoke("q").text == "backup"
    assert switch.invoke("q", config={"configurable": {"llm": "backup"}}).text == "backup"


def test_parallel_fan_out_mixes_runnables_and_functions() -> None:
    assert parallel_fan_out(summarizer()).invoke({"ticket": "a b c"}) == {"short": "a b c", "original": "a b c", "length": 3}
