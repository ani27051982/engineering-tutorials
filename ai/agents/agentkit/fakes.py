"""Offline chat models for the agents lessons.

Author: Animesh Kumar Dubey

STAND-IN NOTICE: nothing in this module talks to a model provider. Every lesson
and test runs against one of these two fakes so results are identical on every
run, with no API key and no network.

1. `ScriptedChatModel` extends langchain-core's own `GenericFakeChatModel`
   (which replays a fixed list of replies) with the one thing it lacks for
   agents: `bind_tools`. The upstream fake raises NotImplementedError there,
   so `create_agent` and every tool-calling graph would refuse it.
2. `RuleChatModel` is a small deterministic "brain": a plain Python function
   looks at the conversation and returns the next `AIMessage` (text or
   tool calls). Use it when the reply must depend on the input (supervisors,
   graphs that are replayed or forked, parallel branches), where a fixed
   script would drift out of step.

Both attach `usage_metadata` computed by `count_tokens` (whitespace words, a
stand-in for a real tokenizer) so budget code can be tested exactly.
"""

from __future__ import annotations

from collections.abc import Callable, Sequence
from typing import Any

from langchain_core.callbacks import CallbackManagerForLLMRun
from langchain_core.language_models.chat_models import BaseChatModel
from langchain_core.language_models.fake_chat_models import GenericFakeChatModel
from langchain_core.messages import AIMessage, BaseMessage, ToolCall
from langchain_core.outputs import ChatGeneration, ChatResult
from langchain_core.runnables import Runnable
from langchain_core.tools import BaseTool
from langchain_core.utils.function_calling import convert_to_openai_tool
from pydantic import Field

Policy = Callable[[list[BaseMessage]], AIMessage | str]


def count_tokens(text: str) -> int:
    """Stand-in tokenizer: one token per whitespace-separated word."""
    return len(text.split())


def _message_text(message: BaseMessage) -> str:
    text = message.content if isinstance(message.content, str) else str(message.content)
    for call in getattr(message, "tool_calls", None) or []:
        text += f" {call['name']} {call['args']}"
    return text


def with_usage(messages: Sequence[BaseMessage], reply: AIMessage) -> AIMessage:
    """Return `reply` with deterministic token usage (input = whole prompt)."""
    if reply.usage_metadata:
        return reply
    input_tokens = sum(count_tokens(_message_text(m)) for m in messages)
    output_tokens = count_tokens(_message_text(reply))
    return reply.model_copy(
        update={
            "usage_metadata": {
                "input_tokens": input_tokens,
                "output_tokens": output_tokens,
                "total_tokens": input_tokens + output_tokens,
            }
        }
    )


def tool_call(name: str, args: dict[str, Any], call_id: str) -> ToolCall:
    """Build one tool call the way a provider returns it (id chosen by the test)."""
    return ToolCall(name=name, args=args, id=call_id, type="tool_call")


def call_tools(*calls: ToolCall, content: str = "") -> AIMessage:
    """An assistant turn that asks for one or more tool calls."""
    return AIMessage(content=content, tool_calls=list(calls))


def _tool_names(tools: Sequence[Any]) -> list[str]:
    names = []
    for t in tools:
        if isinstance(t, BaseTool):
            names.append(t.name)
        else:  # dicts, pydantic classes, plain functions
            names.append(convert_to_openai_tool(t)["function"]["name"])
    return names


class ScriptedChatModel(GenericFakeChatModel):
    """`GenericFakeChatModel` plus `bind_tools`: replays `messages` in order.

    `bind_tools` records the tool names it was given (tests assert on them)
    and returns the model itself, so the script keeps advancing across calls.
    Running out of script raises StopIteration: a test that makes one model
    call too many fails loudly instead of hanging.
    """

    bound_tools: list[str] = Field(default_factory=list)
    seen: list[list[BaseMessage]] = Field(default_factory=list)

    @classmethod
    def from_replies(cls, replies: Sequence[AIMessage | str]) -> "ScriptedChatModel":
        return cls(messages=iter(list(replies)))

    def bind_tools(self, tools: Sequence[Any], *, tool_choice: str | None = None, **kwargs: Any) -> Runnable:  # type: ignore[override]
        self.bound_tools = _tool_names(tools)
        return self

    def _generate(
        self,
        messages: list[BaseMessage],
        stop: list[str] | None = None,
        run_manager: CallbackManagerForLLMRun | None = None,
        **kwargs: Any,
    ) -> ChatResult:
        self.seen.append(list(messages))
        result = super()._generate(messages, stop=stop, run_manager=run_manager, **kwargs)
        reply = result.generations[0].message
        assert isinstance(reply, AIMessage)
        return ChatResult(generations=[ChatGeneration(message=with_usage(messages, reply))])


class RuleChatModel(BaseChatModel):
    """A deterministic chat model driven by a Python `policy(messages)` function.

    The policy returns an `AIMessage` (possibly with tool calls) or a plain
    string. `name_tag` shows up in `_llm_type`, handy when several fakes play
    different agents in one graph.
    """

    policy: Policy
    name_tag: str = "rule"
    bound_tools: list[str] = Field(default_factory=list)
    calls: int = 0

    @property
    def _llm_type(self) -> str:
        return f"rule-fake-{self.name_tag}"

    def bind_tools(self, tools: Sequence[Any], *, tool_choice: str | None = None, **kwargs: Any) -> Runnable:  # type: ignore[override]
        self.bound_tools = _tool_names(tools)
        return self

    def _generate(
        self,
        messages: list[BaseMessage],
        stop: list[str] | None = None,
        run_manager: CallbackManagerForLLMRun | None = None,
        **kwargs: Any,
    ) -> ChatResult:
        self.calls += 1
        out = self.policy(list(messages))
        reply = AIMessage(content=out) if isinstance(out, str) else out
        return ChatResult(generations=[ChatGeneration(message=with_usage(messages, reply))])


def last_human(messages: Sequence[BaseMessage]) -> str:
    """Text of the most recent human message ('' if none)."""
    for m in reversed(messages):
        if m.type == "human":
            return m.content if isinstance(m.content, str) else str(m.content)
    return ""


def tool_results(messages: Sequence[BaseMessage]) -> dict[str, str]:
    """Map tool_call_id -> tool output text for every ToolMessage so far."""
    return {
        m.tool_call_id: (m.content if isinstance(m.content, str) else str(m.content))  # type: ignore[attr-defined]
        for m in messages
        if m.type == "tool"
    }
