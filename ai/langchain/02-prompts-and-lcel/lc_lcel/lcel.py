"""LCEL: composing runnables with ``|``, parallel steps, assign, routing, fallbacks, retries, config.

Author: Animesh Kumar Dubey

Every piece (prompt, model, parser, function, retriever) is a ``Runnable`` with the same
``invoke/batch/stream`` (and async) surface. ``a | b`` makes a ``RunnableSequence``; a dict
becomes a ``RunnableParallel``; a plain function becomes a ``RunnableLambda``. You get streaming,
batching, tracing and config propagation for free, which is the reason to use LCEL at all.
"""

from __future__ import annotations

from operator import itemgetter
from typing import Any

from langchain_core.language_models import BaseChatModel
from langchain_core.output_parsers import StrOutputParser
from langchain_core.prompts import ChatPromptTemplate
from langchain_core.runnables import (
    ConfigurableField,
    Runnable,
    RunnableBranch,
    RunnableConfig,
    RunnableLambda,
    RunnableParallel,
    RunnablePassthrough,
)

from lc_lcel.fakes import TransientError

CLASSIFY = ChatPromptTemplate.from_messages([("system", "Classify: billing, bug or other."), ("human", "{ticket}")])
SUMMARIZE = ChatPromptTemplate.from_messages([("system", "Summarize in six words."), ("human", "{ticket}")])
ROUTE_PROMPTS = {
    "billing": ChatPromptTemplate.from_messages([("system", "billing: be precise about amounts."), ("human", "{ticket}")]),
    "bug": ChatPromptTemplate.from_messages([("system", "bug: ask for steps to reproduce."), ("human", "{ticket}")]),
    "other": ChatPromptTemplate.from_messages([("system", "general: be friendly."), ("human", "{ticket}")]),
}


def normalize(ticket: str) -> str:
    return " ".join(ticket.split())


def triage_chain(classifier: BaseChatModel, summarizer: BaseChatModel) -> Runnable[dict[str, Any], dict[str, Any]]:
    """``{"ticket"}`` -> ``{"ticket", "category", "summary"}``.

    ``RunnablePassthrough.assign`` adds keys and keeps the input; the dict literal is a
    ``RunnableParallel`` whose branches run concurrently on the same input (two model calls in
    the latency of one).
    """
    to_text = StrOutputParser()
    return (
        RunnablePassthrough.assign(ticket=lambda x: normalize(x["ticket"]))
        | {
            "ticket": itemgetter("ticket"),
            "category": CLASSIFY | classifier | to_text,
            "summary": SUMMARIZE | summarizer | to_text,
        }
    ).with_config(run_name="triage")


def route_by_category(state: dict[str, Any]) -> Runnable[dict[str, Any], str]:
    """Routing function: a ``RunnableLambda`` that *returns a runnable* has it invoked next.

    This is the recommended way to branch. The function sees the whole state, can use any
    Python, and the chosen sub-chain still shows up as a child run in traces.
    """
    return ROUTE_PROMPTS.get(state["category"], ROUTE_PROMPTS["other"])


def reply_chain(classifier: BaseChatModel, summarizer: BaseChatModel, writer: BaseChatModel) -> Runnable[dict[str, Any], dict[str, Any]]:
    """Triage, then draft a reply with the prompt chosen for the category."""
    return triage_chain(classifier, summarizer) | RunnablePassthrough.assign(
        reply=RunnableLambda(route_by_category) | writer | StrOutputParser()
    )


def branch_chain(writer: BaseChatModel) -> Runnable[dict[str, Any], str]:
    """The same routing with ``RunnableBranch``: ``(condition, runnable)`` pairs, then a default.

    Conditions are evaluated in order, one by one, so N routes cost N checks; fine for a few.
    """
    return (
        RunnableBranch(
            (lambda s: s["category"] == "billing", ROUTE_PROMPTS["billing"]),
            (lambda s: s["category"] == "bug", ROUTE_PROMPTS["bug"]),
            ROUTE_PROMPTS["other"],
        )
        | writer
        | StrOutputParser()
    )


def with_retries(model: Runnable[Any, Any], *, backoff: bool = True, attempts: int = 3) -> Runnable[Any, Any]:
    """Retry only what is retryable.

    ``retry_if_exception_type`` defaults to ``(Exception,)``: that sends a bad request three
    times for nothing, and pays three times for a reply that fails validation. In production keep jittered exponential
    backoff (``backoff=True``); tests turn it off so they do not sleep.
    """
    return model.with_retry(
        retry_if_exception_type=(TransientError,),
        stop_after_attempt=attempts,
        wait_exponential_jitter=backoff,
        exponential_jitter_params={"initial": 0.5, "max": 8.0} if backoff else None,
    )


def with_backup(primary: Runnable[Any, Any], backup: Runnable[Any, Any], *, backoff: bool = True) -> Runnable[Any, Any]:
    """Retry the primary first, then fall back. Order matters:

    * ``primary.with_retry().with_fallbacks([backup])``: N tries on primary, then the backup.
    * ``primary.with_fallbacks([backup]).with_retry()``: each retry runs primary *and* backup.
    """
    return with_retries(primary, backoff=backoff).with_fallbacks([backup], exceptions_to_handle=(TransientError,))


def tenant_greeting() -> Runnable[dict[str, Any], str]:
    """A ``RunnableLambda`` whose function takes ``config`` receives the run's config.

    Use config (``metadata``, ``configurable``) for per-request context such as tenant or user
    ids: it flows through every nested runnable without threading arguments by hand.
    """

    def greet(state: dict[str, Any], config: RunnableConfig) -> str:
        tenant = config.get("metadata", {}).get("tenant", "unknown")
        return f"Hello {state['name']} from tenant {tenant}"

    return RunnableLambda(greet)


def switchable_model(default: BaseChatModel, **alternatives: BaseChatModel) -> Runnable[Any, Any]:
    """Pick the model per request: ``config={"configurable": {"llm": "backup"}}``."""
    return default.configurable_alternatives(ConfigurableField(id="llm"), default_key="default", **alternatives)


def parallel_fan_out(model: BaseChatModel) -> RunnableParallel[dict[str, Any]]:
    """Explicit ``RunnableParallel``: name the branches, run them together, get a dict back."""
    return RunnableParallel(
        short=SUMMARIZE | model | StrOutputParser(),
        original=itemgetter("ticket"),
        length=lambda x: len(x["ticket"].split()),
    )
