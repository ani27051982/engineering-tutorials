"""Unit tests for lesson 01 (server): in-memory Client(server) pairing, no transport.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json

import pytest
from mcp import Client, MCPError
from mcp.types import INVALID_PARAMS

from first_server.catalogue import Catalogue, CatalogueError
from first_server.server import build_server, demo

pytestmark = [pytest.mark.unit, pytest.mark.anyio]


# ---- the domain, without MCP ----------------------------------------------------------


def test_catalogue_search_matches_title_or_author_case_insensitively() -> None:
    cat = Catalogue.seeded()
    assert [b.id for b in cat.search("LE GUIN")] == ["b3", "b6"]
    assert [b.id for b in cat.search("dune")] == ["b1"]
    assert [b.id for b in cat.search("le guin", available_only=True)] == ["b3"]
    assert len(cat.search("", limit=2)) == 2


def test_catalogue_reserve_flips_availability_and_rejects_twice() -> None:
    cat = Catalogue.seeded()
    assert cat.reserve("b1").available is False
    with pytest.raises(CatalogueError, match="already reserved"):
        cat.reserve("b1")
    with pytest.raises(CatalogueError, match="No book"):
        cat.reserve("b99")


def test_seeded_catalogues_do_not_share_state() -> None:
    a, b = Catalogue.seeded(), Catalogue.seeded()
    a.reserve("b1")
    assert b.get("b1").available is True


# ---- the server through the protocol --------------------------------------------------


@pytest.fixture(params=["auto", "legacy"])
async def client(request: pytest.FixtureRequest):
    """Both protocol eras: 'auto' lands on 2026-07-28, 'legacy' forces the 2025-11-25 handshake."""
    async with Client(build_server(), mode=request.param) as c:
        yield c


async def test_server_identity_and_capabilities(client: Client) -> None:
    assert client.server_info.name == "library-catalogue"
    caps = client.server_capabilities
    assert caps.tools is not None and caps.resources is not None and caps.prompts is not None


async def test_tools_have_input_and_output_schemas(client: Client) -> None:
    tools = {t.name: t for t in (await client.list_tools()).tools}
    assert set(tools) == {"search_books", "reserve_book"}
    search = tools["search_books"]
    assert search.input_schema["required"] == ["query"]
    assert search.input_schema["properties"]["limit"]["maximum"] == 20
    assert search.output_schema["title"] == "SearchResult"
    assert search.annotations.read_only_hint is True
    assert tools["reserve_book"].annotations.read_only_hint is False


async def test_search_returns_structured_and_text_content(client: Client) -> None:
    result = await client.call_tool("search_books", {"query": "le guin"})
    assert result.is_error is False
    assert [b["id"] for b in result.structured_content["books"]] == ["b3", "b6"]
    # The same object is serialised as JSON text for the model to read.
    assert json.loads(result.content[0].text) == result.structured_content


async def test_reserve_then_reserve_again_is_a_tool_error(client: Client) -> None:
    ok = await client.call_tool("reserve_book", {"book_id": "b4"})
    assert ok.structured_content == {"book_id": "b4", "title": "Foundation", "status": "reserved"}
    again = await client.call_tool("reserve_book", {"book_id": "b4"})
    assert again.is_error is True
    assert again.structured_content is None
    assert "already reserved" in again.content[0].text


async def test_schema_violation_never_reaches_the_function(client: Client) -> None:
    result = await client.call_tool("search_books", {"query": "", "limit": 99})
    assert result.is_error is True
    text = result.content[0].text
    assert "query" in text and "limit" in text


async def test_static_and_templated_resources(client: Client) -> None:
    assert [str(r.uri) for r in (await client.list_resources()).resources] == ["catalogue://books"]
    templates = (await client.list_resource_templates()).resource_templates
    assert [t.uri_template for t in templates] == ["catalogue://books/{id}"]
    everything = json.loads((await client.read_resource("catalogue://books")).contents[0].text)
    assert [b["id"] for b in everything] == ["b1", "b2", "b3", "b4", "b5", "b6"]
    one = (await client.read_resource("catalogue://books/b5")).contents[0]
    assert one.mime_type == "application/json"
    assert json.loads(one.text)["title"] == "Hyperion"


async def test_missing_resource_is_a_protocol_error_with_the_uri(client: Client) -> None:
    with pytest.raises(MCPError) as caught:
        await client.read_resource("catalogue://books/b99")
    assert caught.value.code == INVALID_PARAMS
    assert caught.value.error.data == {"uri": "catalogue://books/b99"}


async def test_prompt_embeds_the_record_then_instructs(client: Client) -> None:
    prompts = (await client.list_prompts()).prompts
    assert [(a.name, a.required) for a in prompts[0].arguments] == [("book_id", True), ("audience", False)]
    rendered = await client.get_prompt("summarise_book", {"book_id": "b4"})
    first, second = rendered.messages
    assert first.content.type == "resource"
    assert json.loads(first.content.resource.text)["author"] == "Isaac Asimov"
    assert "for a general reader" in second.content.text


async def test_demo_lines() -> None:
    lines = await demo()
    assert lines[0] == "server: library-catalogue 1.0.0 (2026-07-28)"
    assert lines[-1] == "search_books('le guin') -> ['The Left Hand of Darkness', 'The Dispossessed']"
