"""Executing tool calls: bind, dispatch, inject trusted arguments, return ToolMessages, loop safely.

Author: Animesh Kumar Dubey

``model.bind_tools(tools)`` only *shows* the tools to the model. The model answers with
``AIMessage.tool_calls``; running them is the application's job. This module does that by
hand so every decision is visible. LangChain's ``create_agent`` (``langchain.agents``) and
LangGraph's ``ToolNode`` do the same with more features, but the same rules apply.
"""

from __future__ import annotations

import asyncio
import logging
from collections.abc import Sequence
from dataclasses import dataclass, field

from langchain.messages import AIMessage, HumanMessage, SystemMessage, ToolMessage
from langchain_core.language_models import BaseChatModel
from langchain_core.messages import BaseMessage, ToolCall
from langchain_core.tools import BaseTool

log = logging.getLogger(__name__)

SYSTEM = "You help customers with their orders. Use the tools. Refunds above 500 dollars need a human."


def _with_trusted_args(call: ToolCall, tool: BaseTool, user_id: str) -> ToolCall:
    """Inject ``user_id`` from the authenticated session, overriding anything the model sent.

    ``InjectedToolArg`` hides the argument from the schema, but a model (or a prompt
    injection) can still put it in ``args``. Always overwrite, never ``setdefault``.

    Gotcha: ``tool.args`` is the *model-facing* schema, so injected arguments are missing from
    it. Ask the full input schema (``get_input_schema()``) which arguments the function takes.
    """
    args = dict(call["args"])
    if "user_id" in tool.get_input_schema().model_fields:
        args["user_id"] = user_id
    return {**call, "args": args}


def _failed(call: ToolCall, error: Exception) -> ToolMessage:
    """An error nobody planned for (``handle_tool_error`` covers ``ToolException`` only).

    The details go to the log: a message such as "db-7.internal refused" is not for the model.
    """
    log.error("tool %s failed", call["name"], exc_info=error)
    return ToolMessage(f"{call['name']} failed ({type(error).__name__})", tool_call_id=call["id"], name=call["name"], status="error")


def execute_tool_call(call: ToolCall, tools: dict[str, BaseTool], user_id: str) -> ToolMessage:
    """One call -> one ToolMessage with the same ``tool_call_id`` (providers require the pairing)."""
    tool = tools.get(call["name"])
    if tool is None:
        # Models do hallucinate tool names. Answer with an error message, do not raise.
        return ToolMessage(f"unknown tool {call['name']!r}", tool_call_id=call["id"], name=call["name"], status="error")
    try:
        result = tool.invoke(_with_trusted_args(call, tool, user_id))
    except Exception as error:  # noqa: BLE001 - one failing tool must not end the conversation
        return _failed(call, error)
    assert isinstance(result, ToolMessage)  # invoking with a ToolCall always returns a ToolMessage
    return result


async def aexecute_tool_calls(calls: Sequence[ToolCall], tools: dict[str, BaseTool], user_id: str) -> list[ToolMessage]:
    """Run independent calls concurrently; results keep the order of the calls."""

    async def one(call: ToolCall) -> ToolMessage:
        tool = tools.get(call["name"])
        if tool is None:
            return execute_tool_call(call, tools, user_id)
        try:
            result = await tool.ainvoke(_with_trusted_args(call, tool, user_id))
        except Exception as error:  # noqa: BLE001 - gather() would drop the results of the other calls
            return _failed(call, error)
        assert isinstance(result, ToolMessage)
        return result

    return list(await asyncio.gather(*(one(c) for c in calls)))


@dataclass
class ToolRun:
    """The full transcript of a tool-using exchange and how it ended."""

    messages: list[BaseMessage] = field(default_factory=list)
    steps: int = 0
    stopped_by_limit: bool = False

    @property
    def answer(self) -> str:
        """The model's final text; empty for a run that the step limit cut off."""
        return self.messages[-1].text if self.messages and not self.stopped_by_limit else ""


def run_with_tools(model: BaseChatModel, tools: Sequence[BaseTool], question: str, user_id: str, max_steps: int = 4) -> ToolRun:
    """Model -> tool calls -> tool results -> model, until it answers or ``max_steps`` is hit.

    The step limit is not optional: a model that keeps calling a failing tool would otherwise
    loop (and bill) forever.
    """
    by_name = {t.name: t for t in tools}
    bound = model.bind_tools(list(tools))
    run = ToolRun(messages=[SystemMessage(SYSTEM), HumanMessage(question)])
    while run.steps < max_steps:
        run.steps += 1
        reply = bound.invoke(run.messages)
        assert isinstance(reply, AIMessage)
        run.messages.append(reply)
        if not reply.tool_calls and not reply.invalid_tool_calls:
            return run
        run.messages.extend(execute_tool_call(call, by_name, user_id) for call in reply.tool_calls)
        # Arguments that are not valid JSON arrive here, not in tool_calls. Without an answer the
        # broken call would look like a final reply with no text.
        run.messages.extend(
            ToolMessage("arguments are not valid JSON", tool_call_id=c["id"] or "", name=c["name"], status="error")
            for c in reply.invalid_tool_calls
        )
    run.stopped_by_limit = True
    return run
