"""Fake-model patterns for tests, and the traps in LangChain's own fakes.

Author: Animesh Kumar Dubey

Pick the fake by what the test asserts:

* ``GenericFakeChatModel(messages=iter([...]))``: an exact script of ``AIMessage`` replies
  (tool calls, usage, metadata) and real token streaming. Running past the end raises a bare
  ``StopIteration``, which in async code surfaces as a confusing ``TypeError`` or
  ``RuntimeError``. :func:`strict_script` raises a clear assertion instead.
* ``FakeListChatModel(responses=[...])``: plain strings, *cycles* forever. An extra,
  unexpected model call silently gets the first answer again; assert the call count.
* ``FakeMessagesListChatModel(responses=[...])``: like the above with messages; also cycles.
* A rule-based stand-in (:class:`lc_fakes.RuleChatModel`): reply computed from the input, safe
  under concurrency, and records every prompt, which is what evaluation and prompt tests need.
"""

from __future__ import annotations

from collections.abc import Iterator

from langchain.messages import AIMessage
from langchain_core.language_models.fake_chat_models import GenericFakeChatModel


class ScriptExhausted(AssertionError):
    """The code under test called the model more times than the test scripted."""


def _strict(replies: tuple[AIMessage | str, ...]) -> Iterator[AIMessage | str]:
    yield from replies
    raise ScriptExhausted(f"model called more than the {len(replies)} scripted times")


def strict_script(*replies: AIMessage | str) -> GenericFakeChatModel:
    """A scripted fake that fails loudly on an unexpected extra call."""
    return GenericFakeChatModel(messages=_strict(replies))
