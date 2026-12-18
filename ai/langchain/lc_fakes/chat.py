"""Offline chat models built on LangChain's own fakes.

Author: Animesh Kumar Dubey

LangChain's fakes (``GenericFakeChatModel``, ``FakeListChatModel``, ``FakeMessagesListChatModel``)
replay a script. Two things they do not do, and that some lessons need:

* ``bind_tools``. ``BaseChatModel.bind_tools`` raises ``NotImplementedError`` and
  ``with_structured_output`` refuses any model that does not override it. A real provider
  formats the tools into its request; :class:`ToolCallingFakeChatModel` does the same
  formatting (``convert_to_openai_tool``) and binds the result, so ``bind_tools`` and
  ``with_structured_output`` run LangChain's real code path on top of a scripted reply.
* Answer from the input. A script is order-dependent, so it breaks under concurrency (which
  script entry goes to which thread?) and cannot answer an evaluation set.
  :class:`RuleChatModel` is a STAND-IN: it calls a plain Python function with the messages and
  returns its reply, with ``usage_metadata`` and ``model_name`` filled in like a real provider,
  so caching, token accounting and cost budgets behave as they would in production.
"""

from __future__ import annotations

import asyncio
import json
import re
import threading
import time
from collections.abc import AsyncIterator, Callable, Iterator, Sequence
from typing import Any

from langchain_core.callbacks import AsyncCallbackManagerForLLMRun, CallbackManagerForLLMRun
from langchain_core.language_models import BaseChatModel, LanguageModelInput
from langchain_core.language_models.fake_chat_models import GenericFakeChatModel
from langchain_core.messages import AIMessage, AIMessageChunk, BaseMessage
from langchain_core.outputs import ChatGeneration, ChatGenerationChunk, ChatResult
from langchain_core.runnables import Runnable
from langchain_core.tools import BaseTool
from langchain_core.utils.function_calling import convert_to_openai_tool
from pydantic import ConfigDict, PrivateAttr

from lc_fakes.tokens import count_tokens

#: ``responder(messages, call_kwargs)`` returns the reply. ``call_kwargs`` holds what was bound
#: or passed per call, for example ``tools`` and ``tool_choice`` after ``bind_tools``.
Responder = Callable[[list[BaseMessage], dict[str, Any]], AIMessage | str]

ToolLike = dict[str, Any] | type | Callable[..., Any] | BaseTool


def _bind_tools(model: BaseChatModel, tools: Sequence[ToolLike], tool_choice: str | None, **kwargs: Any) -> Runnable[LanguageModelInput, AIMessage]:
    """What every provider integration does: tools -> provider schema, bound as call kwargs."""
    formatted = [convert_to_openai_tool(t) for t in tools]
    return model.bind(tools=formatted, tool_choice=tool_choice, **kwargs)


class ToolCallingFakeChatModel(GenericFakeChatModel):
    """``GenericFakeChatModel`` (scripted replies) that also supports ``bind_tools``.

    The scripted reply decides which tool calls come back; the bound schemas are what a real
    model would have been shown. Pass ``messages=iter([...])``.
    """

    def bind_tools(  # type: ignore[override]
        self,
        tools: Sequence[ToolLike],
        *,
        tool_choice: str | None = None,
        **kwargs: Any,
    ) -> Runnable[LanguageModelInput, AIMessage]:
        return _bind_tools(self, tools, tool_choice, **kwargs)


def with_usage(message: AIMessage, messages: Sequence[BaseMessage], model_name: str) -> AIMessage:
    """Fill ``usage_metadata`` and ``response_metadata['model_name']`` the way a provider does.

    ``UsageMetadataCallbackHandler`` silently ignores a reply that has no ``model_name``, so a
    fake (or a custom integration) that forgets it reports zero usage.
    """
    updates: dict[str, Any] = {}
    if message.usage_metadata is None:
        input_tokens = sum(count_tokens(m.text) for m in messages)
        output_tokens = count_tokens(message.text)
        updates["usage_metadata"] = {
            "input_tokens": input_tokens,
            "output_tokens": output_tokens,
            "total_tokens": input_tokens + output_tokens,
        }
    if "model_name" not in message.response_metadata:
        updates["response_metadata"] = {**message.response_metadata, "model_name": model_name}
    return message.model_copy(update=updates) if updates else message


class RuleChatModel(BaseChatModel):
    """STAND-IN chat model: the reply is ``responder(messages, call_kwargs)``.

    Thread-safe and order-independent, so it is safe under ``batch``/``abatch`` concurrency.
    Streams word by word (``_stream``/``_astream``), like a provider, so streaming code paths
    (and their cache bypass) are real. ``latency_s`` sleeps inside each call (``time.sleep`` sync, ``asyncio.sleep`` async) so that
    concurrency becomes observable through :attr:`peak_in_flight`; it defaults to 0.
    """

    model_config = ConfigDict(arbitrary_types_allowed=True)

    responder: Responder
    model_name: str = "rule-fake-1"
    latency_s: float = 0.0

    _lock: threading.Lock = PrivateAttr(default_factory=threading.Lock)
    _calls: int = PrivateAttr(default=0)
    _in_flight: int = PrivateAttr(default=0)
    _peak: int = PrivateAttr(default=0)
    _prompts: list[list[BaseMessage]] = PrivateAttr(default_factory=list)

    @property
    def _llm_type(self) -> str:
        return "rule-fake"

    @property
    def _identifying_params(self) -> dict[str, Any]:
        # Part of the cache key (llm_string): two models with different names never share hits.
        return {"model_name": self.model_name}

    # -- bookkeeping, for tests -------------------------------------------------------------
    @property
    def calls(self) -> int:
        """How many times the model actually ran (cache hits do not count)."""
        return self._calls

    @property
    def peak_in_flight(self) -> int:
        """Highest number of calls that were running at the same time."""
        return self._peak

    @property
    def prompts(self) -> list[list[BaseMessage]]:
        """Every message list the model received, in arrival order."""
        return list(self._prompts)

    def _enter(self, messages: list[BaseMessage]) -> None:
        with self._lock:
            self._calls += 1
            self._in_flight += 1
            self._peak = max(self._peak, self._in_flight)
            self._prompts.append(list(messages))

    def _leave(self) -> None:
        with self._lock:
            self._in_flight -= 1

    def _reply(self, messages: list[BaseMessage], kwargs: dict[str, Any]) -> ChatResult:
        raw = self.responder(messages, kwargs)
        message = AIMessage(content=raw) if isinstance(raw, str) else raw
        message = with_usage(message, messages, self.model_name)
        return ChatResult(generations=[ChatGeneration(message=message)])

    def _generate(
        self,
        messages: list[BaseMessage],
        stop: list[str] | None = None,
        run_manager: CallbackManagerForLLMRun | None = None,
        **kwargs: Any,
    ) -> ChatResult:
        self._enter(messages)
        try:
            if self.latency_s:
                time.sleep(self.latency_s)
            return self._reply(messages, kwargs)
        finally:
            self._leave()

    async def _agenerate(
        self,
        messages: list[BaseMessage],
        stop: list[str] | None = None,
        run_manager: AsyncCallbackManagerForLLMRun | None = None,
        **kwargs: Any,
    ) -> ChatResult:
        self._enter(messages)
        try:
            # Always yield once, so concurrent calls really interleave on the event loop.
            await asyncio.sleep(self.latency_s)
            return self._reply(messages, kwargs)
        finally:
            self._leave()

    def _chunks(self, result: ChatResult) -> Iterator[ChatGenerationChunk]:
        """Word-by-word chunks; tool calls and usage ride on the last chunk, as providers send them."""
        message = result.generations[0].message
        assert isinstance(message, AIMessage)
        pieces = re.split(r"(\s+)", message.text) if message.text else [""]
        for index, piece in enumerate(pieces):
            last = index == len(pieces) - 1
            yield ChatGenerationChunk(
                message=AIMessageChunk(
                    content=piece,
                    tool_call_chunks=[
                        {"name": c["name"], "args": json.dumps(c["args"]), "id": c["id"], "index": i}
                        for i, c in enumerate(message.tool_calls)
                    ]
                    if last
                    else [],
                    usage_metadata=message.usage_metadata if last else None,
                    response_metadata=message.response_metadata if last else {},
                    chunk_position="last" if last else None,
                )
            )

    def _stream(
        self,
        messages: list[BaseMessage],
        stop: list[str] | None = None,
        run_manager: CallbackManagerForLLMRun | None = None,
        **kwargs: Any,
    ) -> Iterator[ChatGenerationChunk]:
        for chunk in self._chunks(self._generate(messages, stop, None, **kwargs)):
            if run_manager:
                run_manager.on_llm_new_token(chunk.text, chunk=chunk)
            yield chunk

    async def _astream(
        self,
        messages: list[BaseMessage],
        stop: list[str] | None = None,
        run_manager: AsyncCallbackManagerForLLMRun | None = None,
        **kwargs: Any,
    ) -> AsyncIterator[ChatGenerationChunk]:
        for chunk in self._chunks(await self._agenerate(messages, stop, None, **kwargs)):
            if run_manager:
                await run_manager.on_llm_new_token(chunk.text, chunk=chunk)
            yield chunk

    def bind_tools(  # type: ignore[override]
        self,
        tools: Sequence[ToolLike],
        *,
        tool_choice: str | None = None,
        **kwargs: Any,
    ) -> Runnable[LanguageModelInput, AIMessage]:
        return _bind_tools(self, tools, tool_choice, **kwargs)


def last_human_text(messages: Sequence[BaseMessage]) -> str:
    """Text of the last human message (what most responders react to)."""
    for message in reversed(messages):
        if message.type == "human":
            return message.text
    return ""


def echo_responder(messages: list[BaseMessage], _: dict[str, Any]) -> str:
    """Upper-cases the last human message. Deterministic per input, so ideal for batching."""
    return f"ECHO: {last_human_text(messages).upper()}"
