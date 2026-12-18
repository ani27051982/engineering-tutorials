"""Unit tests for lesson 02 (client): discovery, calls, error handling, pagination.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass, field

import pytest
from mcp import Client
from mcp.types import CallToolResult, ImageContent, ListToolsResult, TextContent, Tool

from client_basics.client import ToolCallFailed, call_tool_checked, explore, first_text, list_all_tools
from first_server.server import build_server

pytestmark = [pytest.mark.unit, pytest.mark.anyio]


@pytest.fixture
async def client():
    async with Client(build_server()) as c:
        yield c


async def test_call_tool_checked_returns_structured_content(client: Client) -> None:
    data = await call_tool_checked(client, "search_books", {"query": "asimov"})
    assert [b["id"] for b in data["books"]] == ["b4"]


async def test_call_tool_checked_turns_is_error_into_an_exception(client: Client) -> None:
    with pytest.raises(ToolCallFailed) as caught:
        await call_tool_checked(client, "reserve_book", {"book_id": "b2"})
    assert caught.value.tool == "reserve_book"
    assert "already reserved" in caught.value.message


async def test_explore_covers_every_feature_family(client: Client) -> None:
    t = await explore(client)
    assert t["capabilities"] == {"tools": True, "resources": True, "prompts": True}
    assert t["tools"] == {"search_books": ["query"], "reserve_book": ["book_id"]}
    assert t["search"] == ["b3"]
    assert t["b3_available_after_reserve"] is False
    assert set(t["tool_errors"]) == {"domain_error", "validation_error", "unknown_tool"}
    assert t["missing_resource"]["code"] == -32602
    assert t["prompt_messages"] == ["user:resource", "user:text"]


def test_first_text_skips_non_text_blocks_and_keeps_first_line() -> None:
    result = CallToolResult(
        content=[
            ImageContent(type="image", data="AA==", mime_type="image/png"),
            TextContent(type="text", text="line one\nline two"),
        ]
    )
    assert first_text(result) == "line one"


@dataclass
class PagingClient:
    """Just enough of Client to exercise cursor handling."""

    pages: dict[str | None, ListToolsResult]
    cursors_seen: list[str | None] = field(default_factory=list)

    async def list_tools(self, *, cursor: str | None = None) -> ListToolsResult:
        self.cursors_seen.append(cursor)
        return self.pages[cursor]


def _tool(name: str) -> Tool:
    return Tool(name=name, input_schema={"type": "object"})


async def test_list_all_tools_follows_cursors() -> None:
    fake = PagingClient(
        pages={
            None: ListToolsResult(tools=[_tool("a")], next_cursor="p2"),
            "p2": ListToolsResult(tools=[_tool("b")], next_cursor="p3"),
            "p3": ListToolsResult(tools=[_tool("c")]),
        }
    )
    assert [t.name for t in await list_all_tools(fake)] == ["a", "b", "c"]  # type: ignore[arg-type]
    assert fake.cursors_seen == [None, "p2", "p3"]


async def test_list_all_tools_refuses_an_endless_cursor_chain() -> None:
    fake = PagingClient(pages={None: ListToolsResult(tools=[], next_cursor=None)})
    fake.pages[None] = ListToolsResult(tools=[], next_cursor="loop")
    fake.pages["loop"] = ListToolsResult(tools=[], next_cursor="loop")
    with pytest.raises(RuntimeError, match="did not terminate"):
        await list_all_tools(fake)  # type: ignore[arg-type]
