"""Lesson 01: an MCP server exposing tools, resources (static and templated) and a prompt.

Author: Animesh Kumar Dubey

`build_server()` is a factory, not a module-level singleton, so every test and every
transport gets its own catalogue state. The demo (`python -m first_server.server`)
connects the SDK's in-memory `Client` to the server and prints what a host would see.
"""

from __future__ import annotations

import json
from typing import Annotated, Any, Literal

import anyio
from mcp import Client, MCPError
from mcp.server.mcpserver import MCPServer
from mcp.server.mcpserver.exceptions import ResourceNotFoundError, ToolError
from mcp.server.mcpserver.prompts.base import Message, UserMessage
from mcp.types import INVALID_PARAMS, EmbeddedResource, TextContent, TextResourceContents, ToolAnnotations
from pydantic import BaseModel, Field

from first_server.catalogue import Book, Catalogue, CatalogueError

SERVER_NAME = "library-catalogue"
SERVER_VERSION = "1.0.0"
BOOK_URI_TEMPLATE = "catalogue://books/{id}"


class SearchResult(BaseModel):
    """Structured output of search_books. Its JSON Schema becomes the tool's outputSchema."""

    query: str
    total: int = Field(description="Number of books returned (after the limit).")
    books: list[Book]


class Reservation(BaseModel):
    """Structured output of reserve_book."""

    book_id: str
    title: str
    status: Literal["reserved"]


def build_server(catalogue: Catalogue | None = None, **server_options: Any) -> MCPServer:
    """Create a fresh library server around `catalogue` (a seeded one by default).

    `server_options` go straight to `MCPServer(...)`; lesson 05 passes `token_verifier`,
    `auth` and `middleware` through here to secure the very same tools.
    """
    cat = catalogue if catalogue is not None else Catalogue.seeded()
    mcp = MCPServer(
        SERVER_NAME,
        version=SERVER_VERSION,
        instructions="Search the library catalogue and reserve available books.",
        # Quiet by default: INFO lines would clutter demos and stdio subprocess stderr.
        log_level="WARNING",
        **server_options,
    )

    # ---- tools ------------------------------------------------------------------------
    # The signature IS the input schema (pydantic builds it). Field(...) constraints are
    # enforced before the function runs, and the return annotation becomes outputSchema.
    @mcp.tool(annotations=ToolAnnotations(read_only_hint=True, open_world_hint=False))
    def search_books(
        query: Annotated[str, Field(min_length=1, max_length=100, description="Words from a title or author.")],
        available_only: Annotated[bool, Field(description="Only return books that can be reserved.")] = False,
        limit: Annotated[int, Field(ge=1, le=20, description="Maximum number of results.")] = 10,
    ) -> SearchResult:
        """Search the library catalogue by title or author (case-insensitive substring match)."""
        books = cat.search(query, available_only=available_only, limit=limit)
        return SearchResult(query=query, total=len(books), books=books)

    @mcp.tool(annotations=ToolAnnotations(read_only_hint=False, destructive_hint=False, idempotent_hint=False))
    def reserve_book(
        book_id: Annotated[str, Field(description="Catalogue id from search_books, e.g. 'b1'.")],
    ) -> Reservation:
        """Reserve one available copy of a book by its catalogue id."""
        try:
            book = cat.reserve(book_id)
        except CatalogueError as exc:
            # ToolError -> CallToolResult(is_error=True) with this text: the model can self-correct.
            raise ToolError(str(exc)) from exc
        return Reservation(book_id=book.id, title=book.title, status="reserved")

    # ---- resources --------------------------------------------------------------------
    # A static resource has no URI variables; a templated one is listed under
    # resources/templates/list and matched against the URI the client reads.
    @mcp.resource("catalogue://books", name="all-books", mime_type="application/json")
    def all_books() -> str:
        """Every book in the catalogue as a JSON array."""
        return json.dumps([b.model_dump() for b in cat.all()], indent=2)

    @mcp.resource(BOOK_URI_TEMPLATE, name="book", mime_type="application/json")
    def book_by_id(id: str) -> str:  # noqa: A002 - must match the {id} URI variable
        """One book as a JSON object."""
        book = cat.get(id)
        if book is None:
            # Resources have no is_error result: this becomes JSON-RPC -32602 with the URI in data.
            raise ResourceNotFoundError(f"No book with id {id!r}")
        return book.model_dump_json(indent=2)

    # ---- prompts ----------------------------------------------------------------------
    @mcp.prompt(title="Summarise a book")
    def summarise_book(book_id: str, audience: str = "a general reader") -> list[Message]:
        """Ask the model for a three-sentence summary of one catalogue entry."""
        book = cat.get(book_id)
        if book is None:
            # A plain exception here would surface as a generic -32603 "Internal server
            # error" (and a traceback in our log). The caller sent a bad argument, so say so.
            raise MCPError(code=INVALID_PARAMS, message=f"No book with id {book_id!r}", data={"book_id": book_id})
        record = EmbeddedResource(
            type="resource",
            resource=TextResourceContents(
                uri=f"catalogue://books/{book.id}",
                mime_type="application/json",
                text=book.model_dump_json(),
            ),
        )
        return [
            UserMessage(content=record),
            UserMessage(
                content=TextContent(
                    type="text",
                    text=f"Summarise '{book.title}' by {book.author} ({book.year}) in three sentences "
                    f"for {audience}. Use only the catalogue record above.",
                )
            ),
        ]

    return mcp


async def demo() -> list[str]:
    """Return the lines the demo prints (kept as data so tests can pin them)."""
    lines: list[str] = []
    async with Client(build_server()) as client:
        lines.append(f"server: {client.server_info.name} {client.server_info.version} ({client.protocol_version})")
        tools = await client.list_tools()
        for tool in tools.tools:
            params = ", ".join(tool.input_schema["properties"])
            lines.append(f"tool: {tool.name}({params}) -> {tool.output_schema['title']}")
        for res in (await client.list_resources()).resources:
            lines.append(f"resource: {res.uri}")
        for tpl in (await client.list_resource_templates()).resource_templates:
            lines.append(f"resource template: {tpl.uri_template}")
        for prompt in (await client.list_prompts()).prompts:
            lines.append(f"prompt: {prompt.name}({', '.join(a.name for a in prompt.arguments or [])})")
        result = await client.call_tool("search_books", {"query": "le guin"})
        titles = [b["title"] for b in result.structured_content["books"]]
        lines.append(f"search_books('le guin') -> {titles}")
    return lines


def main() -> None:
    for line in anyio.run(demo):
        print(line)


if __name__ == "__main__":
    main()
