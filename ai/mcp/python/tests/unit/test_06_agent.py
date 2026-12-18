"""Unit tests for lesson 06: the scripted model and the LangGraph loop, without MCP.

Author: Animesh Kumar Dubey

The MCP adapter (langchain-mcp-adapters) needs mcp 1.x, so it lives in a second venv and is
exercised by the integration suite. Here the graph gets plain LangChain tools that mimic
the adapter's output shape (content plus an artifact holding `structured_content`, and
ToolMessage(status="error") for failures), so the agent logic is tested on its own.
"""

from __future__ import annotations

from typing import Any

import pytest
from langchain_core.messages import AIMessage, HumanMessage, ToolMessage
from langchain_core.tools import StructuredTool, ToolException
from langgraph.errors import GraphRecursionError

from first_server.catalogue import Catalogue, CatalogueError
from mcp_agent.fake_model import (
    ScriptedToolCallingModel,
    last_tool_result,
    library_agent_script,
    reserve_by_id_script,
)
from mcp_agent.graph import build_agent, run_agent, summarise

pytestmark = [pytest.mark.unit, pytest.mark.anyio]


def catalogue_tools(cat: Catalogue) -> list[StructuredTool]:
    def search_books(query: str, available_only: bool = False, limit: int = 10) -> tuple[str, dict[str, Any]]:
        """Search the catalogue by title or author."""
        books = [b.model_dump() for b in cat.search(query, available_only=available_only, limit=limit)]
        payload = {"query": query, "total": len(books), "books": books}
        return str(payload), {"structured_content": payload}

    def reserve_book(book_id: str) -> tuple[str, dict[str, Any]]:
        """Reserve a book by id."""
        try:
            book = cat.reserve(book_id)
        except CatalogueError as exc:
            raise ToolException(str(exc)) from exc
        payload = {"book_id": book.id, "title": book.title, "status": "reserved"}
        return str(payload), {"structured_content": payload}

    return [
        StructuredTool.from_function(f, response_format="content_and_artifact", handle_tool_error=True)
        for f in (search_books, reserve_book)
    ]


def model(steps: list[Any]) -> ScriptedToolCallingModel:
    return ScriptedToolCallingModel(messages=iter(steps))


async def test_agent_searches_then_reserves() -> None:
    cat = Catalogue.seeded()
    agent = build_agent(model(library_agent_script("le guin")), catalogue_tools(cat))
    messages = await run_agent(agent, "Reserve something by Le Guin.")
    assert summarise(messages) == [
        "human: Reserve something by Le Guin.",
        "ai -> search_books(available_only=True, query='le guin')",
        "tool[search_books] success: books=b3",
        "ai -> reserve_book(book_id='b3')",
        "tool[reserve_book] success: book_id=b3,status=reserved,title=The Left Hand of Darkness",
        "ai: Reserved 'The Left Hand of Darkness' (b3) for you.",
    ]
    assert cat.get("b3").available is False


async def test_agent_reports_when_nothing_is_available() -> None:
    cat = Catalogue.seeded()
    cat.reserve("b3")
    agent = build_agent(model(library_agent_script("le guin")), catalogue_tools(cat))
    messages = await run_agent(agent, "Reserve something by Le Guin.")
    assert messages[-1].content == "Sorry, nothing matching 'le guin' is available right now."
    assert sum(isinstance(m, ToolMessage) for m in messages) == 1


async def test_tool_errors_reach_the_model_as_error_messages() -> None:
    agent = build_agent(model(reserve_by_id_script("b2")), catalogue_tools(Catalogue.seeded()))
    messages = await run_agent(agent, "Please reserve book b2.")
    tool_message = next(m for m in messages if isinstance(m, ToolMessage))
    assert tool_message.status == "error"
    assert messages[-1].content == (
        "I could not reserve it. The library said: 'Neuromancer' (b2) is already reserved or on loan."
    )


async def test_bind_tools_records_the_schemas_the_model_sees() -> None:
    fake = model([])
    build_agent(fake, catalogue_tools(Catalogue.seeded()))
    by_name = {t["name"]: t for t in fake.bound_tools}
    assert sorted(by_name) == ["reserve_book", "search_books"]
    assert by_name["search_books"]["parameters"]["required"] == ["query"]
    assert by_name["reserve_book"]["description"] == "Reserve a book by id."


async def test_recursion_limit_stops_a_model_that_never_stops() -> None:
    def forever():
        while True:
            yield AIMessage(content="", tool_calls=[{"id": "c", "name": "search_books", "args": {"query": "x"}}])

    agent = build_agent(ScriptedToolCallingModel(messages=forever()), catalogue_tools(Catalogue.seeded()))
    with pytest.raises(GraphRecursionError):
        await run_agent(agent, "loop", max_steps=6)


def test_last_tool_result_prefers_structured_content_then_json_then_text() -> None:
    structured = ToolMessage(content="ignored", tool_call_id="1", artifact={"structured_content": {"a": 1}})
    as_json = ToolMessage(content=[{"type": "text", "text": '{"b": 2}'}], tool_call_id="2")
    plain = ToolMessage(content="not json", tool_call_id="3")
    assert last_tool_result([HumanMessage("q"), structured])[1] == {"a": 1}
    assert last_tool_result([structured, as_json])[1] == {"b": 2}
    assert last_tool_result([as_json, plain])[1] == "not json"


def test_scripted_model_accepts_plain_strings() -> None:
    assert model(["hello"]).invoke("hi").content == "hello"
