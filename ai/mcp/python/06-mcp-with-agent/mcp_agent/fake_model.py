"""A deterministic tool-calling chat model for offline agent tests.

Author: Animesh Kumar Dubey

LangChain's `GenericFakeChatModel` replays a fixed list of messages, but it has no
`bind_tools()` (the base class raises NotImplementedError) and it cannot react to tool
results. This subclass adds exactly those two things and nothing else:

  * `bind_tools()` records which tools the agent offered (so tests can assert on the
    names and JSON schemas that came from MCP) and returns the model itself;
  * a scripted step may be a callable `(conversation) -> AIMessage`, so a later step can
    read the previous ToolMessage, like a real model would.

It is a STAND-IN for a real provider model (ChatAnthropic, ChatOpenAI, ...). Swapping it
for one is a one-line change in `library_agent_script` callers; nothing else moves.
"""

from __future__ import annotations

import json
from collections.abc import Callable, Iterator, Sequence
from typing import Any

from langchain_core.language_models.fake_chat_models import GenericFakeChatModel
from langchain_core.messages import AIMessage, BaseMessage, ToolMessage
from langchain_core.outputs import ChatGeneration, ChatResult
from langchain_core.tools import BaseTool
from langchain_core.utils.function_calling import convert_to_openai_tool

Step = AIMessage | str | Callable[[list[BaseMessage]], AIMessage]


class ScriptedToolCallingModel(GenericFakeChatModel):
    """GenericFakeChatModel plus bind_tools() and steps that can read the conversation."""

    messages: Iterator[Step]  # type: ignore[assignment]
    bound_tools: list[dict[str, Any]] = []

    def bind_tools(self, tools: Sequence[BaseTool | dict[str, Any]], **_: Any) -> ScriptedToolCallingModel:
        # Record the provider-facing form (OpenAI function format): this is the exact JSON
        # Schema a real model would receive, built from the MCP tool's inputSchema.
        self.bound_tools = [convert_to_openai_tool(t)["function"] for t in tools]
        return self

    def _generate(self, messages: list[BaseMessage], stop: Any = None, run_manager: Any = None, **kwargs: Any) -> ChatResult:
        step = next(self.messages)
        message = step(messages) if callable(step) else step
        if isinstance(message, str):
            message = AIMessage(content=message)
        return ChatResult(generations=[ChatGeneration(message=message)])


def last_tool_result(conversation: list[BaseMessage]) -> tuple[ToolMessage, Any]:
    """The newest ToolMessage and its parsed JSON payload (MCP structured content if present).

    langchain-mcp-adapters returns MCP results as content blocks plus an artifact holding
    `structured_content`; prefer the artifact, fall back to parsing the text block.
    """
    message = next(m for m in reversed(conversation) if isinstance(m, ToolMessage))
    artifact = getattr(message, "artifact", None)
    if isinstance(artifact, dict) and artifact.get("structured_content") is not None:
        return message, artifact["structured_content"]
    content = message.content
    text = content if isinstance(content, str) else "".join(b.get("text", "") for b in content if isinstance(b, dict))
    try:
        return message, json.loads(text)
    except ValueError:
        return message, text


def report_reservation(conversation: list[BaseMessage]) -> AIMessage:
    """Final answer after reserve_book: success, or the server's error text (status='error')."""
    message, payload = last_tool_result(conversation)
    if message.status == "error":
        text = message.content if isinstance(message.content, str) else str(payload)
        return AIMessage(content=f"I could not reserve it. The library said: {text}")
    return AIMessage(content=f"Reserved '{payload['title']}' ({payload['book_id']}) for you.")


def reserve_by_id_script(book_id: str) -> list[Step]:
    """'Reserve book <id>': one tool call, then report (exercises the error path)."""
    call = AIMessage(content="", tool_calls=[{"id": "call_reserve", "name": "reserve_book", "args": {"book_id": book_id}}])
    return [call, report_reservation]


def library_agent_script(author: str) -> list[Step]:
    """The scripted 'reasoning' for: find an available book by `author` and reserve it."""

    def choose_book(conversation: list[BaseMessage]) -> AIMessage:
        _, found = last_tool_result(conversation)
        books = found.get("books", []) if isinstance(found, dict) else []
        if not books:
            return AIMessage(content=f"Sorry, nothing matching {author!r} is available right now.")
        return AIMessage(
            content="",
            tool_calls=[{"id": "call_reserve", "name": "reserve_book", "args": {"book_id": books[0]["id"]}}],
        )

    search = AIMessage(
        content="",
        tool_calls=[
            {"id": "call_search", "name": "search_books", "args": {"query": author, "available_only": True}}
        ],
    )
    return [search, choose_book, report_reservation]
