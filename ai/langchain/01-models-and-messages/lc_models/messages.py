"""Message types, coercion, content blocks, tool-call pairing and history trimming.

Author: Animesh Kumar Dubey

A chat model takes a list of messages and returns an ``AIMessage``. Everything else in
LangChain (prompts, tools, memory, agents) is a way of building that list.
"""

from __future__ import annotations

import json
from collections.abc import Sequence

from langchain.messages import AIMessage, HumanMessage, SystemMessage, ToolMessage, trim_messages
from langchain_core.messages import BaseMessage, convert_to_messages

from lc_fakes import count_tokens


def support_conversation() -> list[BaseMessage]:
    """A complete tool-using exchange: system, user, AI tool call, tool result, AI answer."""
    return [
        SystemMessage("You are a support assistant. Be brief."),
        HumanMessage("Where is order 42?"),
        AIMessage(
            content="",
            tool_calls=[{"name": "order_status", "args": {"order_id": 42}, "id": "call_1", "type": "tool_call"}],
        ),
        ToolMessage(content="shipped, arrives Friday", tool_call_id="call_1", name="order_status"),
        AIMessage("Order 42 has shipped and arrives on Friday."),
    ]


def coerce(raw: Sequence[object]) -> list[BaseMessage]:
    """Tuples, OpenAI-style dicts and strings all become typed messages.

    ``("human", ...)``, ``("user", ...)`` and ``{"role": "user"}`` are the same thing. Coercing at
    the boundary (an HTTP handler, a stored transcript) keeps the rest of the code typed.
    """
    return convert_to_messages(raw)  # type: ignore[arg-type]


def tool_pairing_problems(messages: Sequence[BaseMessage]) -> list[str]:
    """Find tool calls without results and results without calls.

    Providers reject a history where an assistant tool call is not followed by a ToolMessage
    with the same ``tool_call_id`` (and vice versa). This is the most common cause of a 400
    after trimming or editing a stored conversation.
    """
    problems: list[str] = []
    pending: dict[str, str] = {}
    for message in messages:
        if isinstance(message, ToolMessage):
            if message.tool_call_id not in pending:
                problems.append(f"tool result {message.tool_call_id} has no matching call")
            pending.pop(message.tool_call_id, None)
            continue
        if pending and message.type in ("human", "ai"):
            problems.extend(f"tool call {call_id} ({name}) has no result" for call_id, name in pending.items())
            pending.clear()
        if isinstance(message, AIMessage):
            pending.update({call["id"]: call["name"] for call in message.tool_calls if call["id"]})
    problems.extend(f"tool call {call_id} ({name}) has no result" for call_id, name in pending.items())
    return problems


def history_tokens(messages: Sequence[BaseMessage]) -> int:
    """Stand-in token cost of a message list: content, tool calls (name and arguments) and 3
    tokens of overhead per message. A counter that forgets the arguments lets a long history
    through, because ``.text`` of a message that only calls tools is empty.

    Gotcha: ``trim_messages`` decides whether a counter takes one message or a list by checking
    ``annotation is BaseMessage`` on its first parameter. Under ``from __future__ import
    annotations`` (as in this file) the annotation is the *string* ``"BaseMessage"``, so a
    per-message counter is silently called with a list. Write list counters, as here.
    """
    calls = [c for m in messages for c in getattr(m, "tool_calls", [])]
    return sum(count_tokens(m.text) + 3 for m in messages) + sum(count_tokens(f"{c['name']} {json.dumps(c['args'])}") for c in calls)


def trim_history(messages: Sequence[BaseMessage], max_tokens: int, *, safe: bool = True) -> list[BaseMessage]:
    """Keep the newest messages that fit ``max_tokens``, always keep the system prompt.

    ``start_on="human"`` stops the window from starting on an orphan AI or Tool message;
    ``end_on`` would do the same at the other end. Without them trimming produces exactly the
    broken tool pairing that :func:`tool_pairing_problems` detects (``safe=False`` shows it).
    """
    return trim_messages(
        messages,
        max_tokens=max_tokens,
        token_counter=history_tokens,
        strategy="last",
        include_system=True,
        start_on="human" if safe else None,
        allow_partial=False,
    )


def describe(messages: Sequence[BaseMessage]) -> list[str]:
    """One line per message: ``type: text`` (tool calls shown by name), ids left out."""
    lines = []
    for message in messages:
        if isinstance(message, AIMessage) and message.tool_calls:
            calls = ", ".join(f"{c['name']}({c['args']})" for c in message.tool_calls)
            lines.append(f"ai: -> {calls}")
        else:
            lines.append(f"{message.type}: {message.text}")
    return lines


def standard_blocks(message: AIMessage) -> list[dict[str, object]]:
    """Provider-neutral content blocks (``.content_blocks``), new in LangChain 1.0.

    ``.content`` stays whatever the provider sent (a string, or a provider-specific list such as
    Anthropic's ``thinking`` blocks); ``.content_blocks`` translates it into the standard types
    (``text``, ``reasoning``, ``tool_call``, ``image``...). ``.text`` joins the text blocks.
    """
    return [dict(block) for block in message.content_blocks]
