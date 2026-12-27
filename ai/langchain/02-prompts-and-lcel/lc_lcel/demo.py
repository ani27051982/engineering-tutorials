"""Lesson 02 demo: prompt templates and LCEL composition on offline stand-in models.

Author: Animesh Kumar Dubey

Run: ``make run L=02``.
"""

from __future__ import annotations

from typing import Any

from langchain.messages import AIMessage, HumanMessage

from lc_fakes import RuleChatModel
from lc_fakes.report import print_report
from lc_lcel.fakes import Flaky, PermanentError, classify_responder, reply_responder, summarize_responder
from lc_lcel.lcel import branch_chain, parallel_fan_out, reply_chain, switchable_model, tenant_greeting, with_backup, with_retries
from lc_lcel.prompts import few_shot_classifier_prompt, json_example_prompt_fstring, json_example_prompt_mustache, support_prompt


def _models() -> tuple[RuleChatModel, RuleChatModel, RuleChatModel]:
    return (
        RuleChatModel(responder=classify_responder, model_name="classifier"),
        RuleChatModel(responder=summarize_responder, model_name="summarizer"),
        RuleChatModel(responder=reply_responder, model_name="writer"),
    )


def _rendered(messages: list[Any]) -> list[str]:
    return [f"{m.type}: {m.text}" for m in messages]


def run_demo() -> dict[str, Any]:
    prompt = support_prompt()
    first_turn = prompt.invoke({"tone": "calm", "question": "Where is my parcel?"}).to_messages()
    later_turn = prompt.invoke(
        {"tone": "calm", "question": "And now?", "history": [HumanMessage("Where is my parcel?"), AIMessage("It ships today.")]}
    ).to_messages()
    try:
        prompt.invoke({"question": "no tone given"})
        missing = "no error"
    except KeyError as exc:
        missing = str(exc).split(".")[0].strip("'\"")

    classifier, summarizer, writer = _models()
    tickets = [
        {"ticket": "I was   charged twice for order 77 and want a refund"},
        {"ticket": "The app crashes when I open my basket"},
        {"ticket": "Do you ship to Iceland?"},
    ]
    replies = reply_chain(classifier, summarizer, writer).batch(tickets)
    branch_replies = [branch_chain(writer).invoke({"ticket": r["ticket"], "category": r["category"]}) for r in replies]

    flaky = Flaky(failures=2)
    retried = with_retries(RuleChatModel(responder=flaky), backoff=False).invoke("hi").text

    always_down = Flaky(failures=99)
    backup = RuleChatModel(responder=lambda m, k: "answered by backup", model_name="backup")
    fell_back = with_backup(RuleChatModel(responder=always_down, model_name="primary"), backup, backoff=False).invoke("hi").text

    permanent = Flaky(failures=99, error=PermanentError)
    try:
        with_retries(RuleChatModel(responder=permanent), backoff=False).invoke("hi")
        permanent_result = "no error"
    except PermanentError as exc:
        permanent_result = f"{exc} (not retried)"

    switch = switchable_model(writer, backup=backup)
    return {
        "first_turn": _rendered(first_turn),
        "later_turn": _rendered(later_turn),
        "missing_variable": missing,
        "fstring_json": json_example_prompt_fstring().invoke({"ticket": "T1"}).to_messages()[0].text,
        "mustache_json": json_example_prompt_mustache().invoke({"ticket": "T1"}).to_messages()[0].text,
        "few_shot_messages": _rendered(few_shot_classifier_prompt().invoke({"ticket": "Refund please"}).to_messages()),
        "triage": [{k: r[k] for k in ("category", "summary", "reply")} for r in replies],
        "branch_replies": branch_replies,
        "fan_out": parallel_fan_out(summarizer).invoke({"ticket": "one two three four five six seven"}),
        "retry_result": retried,
        "retry_attempts": flaky.attempts,
        "fallback_result": fell_back,
        "primary_attempts_before_fallback": always_down.attempts,
        "permanent_error": permanent_result,
        "permanent_attempts": permanent.attempts,
        "config_metadata": tenant_greeting().invoke({"name": "Ada"}, config={"metadata": {"tenant": "acme"}}),
        "configurable_default": switch.invoke("hello").text,
        "configurable_backup": switch.with_config(configurable={"llm": "backup"}).invoke("hello").text,
    }


def main() -> None:
    print_report("Lesson 02: prompts and LCEL", run_demo())


if __name__ == "__main__":
    main()
