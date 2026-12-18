"""Lesson 02: an MCP client that discovers, calls, reads and handles every kind of failure.

Author: Animesh Kumar Dubey

`explore(client)` takes an already-connected `mcp.Client` and walks the library server
the way a host application does. It does not care which transport the client uses, so
lesson 03 runs the exact same function over stdio and Streamable HTTP and compares the
transcripts. The demo connects in memory (`Client(server_object)`).
"""

from __future__ import annotations

import json
from typing import Any

import anyio
from mcp import Client, MCPError
from mcp.types import CallToolResult, TextContent, Tool


class ToolCallFailed(Exception):
    """Raised by `call_tool_checked` when the server answered with is_error=True."""

    def __init__(self, tool: str, message: str) -> None:
        super().__init__(f"{tool}: {message}")
        self.tool = tool
        self.message = message


async def list_all_tools(client: Client) -> list[Tool]:
    """Follow next_cursor until the listing ends. Servers MAY paginate; never assume one page."""
    tools: list[Tool] = []
    cursor: str | None = None
    for _ in range(100):  # a server that never ends its cursor chain must not hang us
        page = await client.list_tools(cursor=cursor)
        tools.extend(page.tools)
        cursor = page.next_cursor
        if cursor is None:
            return tools
    raise RuntimeError("tools/list pagination did not terminate after 100 pages")


def first_text(result: CallToolResult) -> str:
    """The text a model would read: the first text block, trimmed to its first line."""
    for block in result.content:
        if isinstance(block, TextContent):
            return block.text.splitlines()[0]
    return ""


async def call_tool_checked(client: Client, name: str, arguments: dict[str, Any]) -> dict[str, Any]:
    """Call a tool and return its structured content, turning is_error into an exception.

    A tool failure is NOT a Python exception on the client: it is a normal result with
    is_error=True. Code that reads `structured_content` without checking the flag gets
    None and fails somewhere far away. Application code (not a model) wants this wrapper.
    """
    result = await client.call_tool(name, arguments)
    if result.is_error:
        raise ToolCallFailed(name, first_text(result))
    if result.structured_content is None:
        raise ToolCallFailed(name, "tool returned no structured content")
    return result.structured_content


async def explore(client: Client) -> dict[str, Any]:
    """Walk the library server and return a JSON-able transcript of what came back."""
    t: dict[str, Any] = {}

    # 1. Discovery. Capabilities say which feature families exist at all.
    caps = client.server_capabilities
    t["capabilities"] = {
        "tools": caps.tools is not None,
        "resources": caps.resources is not None,
        "prompts": caps.prompts is not None,
    }
    tools = await list_all_tools(client)
    t["tools"] = {tool.name: sorted(tool.input_schema.get("required", [])) for tool in tools}

    # 2. A successful call: structured content for code, text content for the model.
    found = await call_tool_checked(client, "search_books", {"query": "le guin", "available_only": True})
    t["search"] = [b["id"] for b in found["books"]]

    # 3. Three different failures that all come back as is_error=True results.
    reserved = await call_tool_checked(client, "reserve_book", {"book_id": "b3"})
    t["reserve"] = reserved["status"]
    errors: dict[str, str] = {}
    for label, name, args in [
        ("domain_error", "reserve_book", {"book_id": "b3"}),  # already reserved: ToolError
        ("validation_error", "search_books", {"query": "", "limit": 99}),  # schema: never reaches the function
        ("unknown_tool", "renew_book", {"book_id": "b3"}),
    ]:
        try:
            await call_tool_checked(client, name, args)
        except ToolCallFailed as exc:
            errors[label] = exc.message
    t["tool_errors"] = errors

    # 4. Resources: static, templated, and a protocol error (resources have no is_error).
    everything = await client.read_resource("catalogue://books")
    t["all_books_count"] = len(json.loads(everything.contents[0].text))
    one = await client.read_resource("catalogue://books/b3")
    t["b3_available_after_reserve"] = json.loads(one.contents[0].text)["available"]
    try:
        await client.read_resource("catalogue://books/b99")
    except MCPError as exc:
        t["missing_resource"] = {"code": exc.code, "message": exc.message}

    # 5. Prompts: the server renders messages, the client (host) sends them to its model.
    prompt = await client.get_prompt("summarise_book", {"book_id": "b1", "audience": "a ten year old"})
    t["prompt_messages"] = [f"{m.role}:{m.content.type}" for m in prompt.messages]
    t["prompt_instruction"] = prompt.messages[-1].content.text
    try:
        await client.get_prompt("summarise_book", {"book_id": "b99"})
    except MCPError as exc:
        t["missing_prompt"] = {"code": exc.code, "message": exc.message}
    return t


async def demo() -> dict[str, Any]:
    # Imported here so this module has no hard dependency on lesson 01 for library use.
    from first_server.server import build_server

    async with Client(build_server()) as client:
        transcript = await explore(client)
        transcript["protocol_version"] = client.protocol_version
        return transcript


def main() -> None:
    print(json.dumps(anyio.run(demo), indent=2))


if __name__ == "__main__":
    main()
