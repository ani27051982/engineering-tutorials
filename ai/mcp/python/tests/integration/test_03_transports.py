"""Integration tests for lesson 03: stdio subprocesses and a real Streamable HTTP server.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import httpx2
import pytest
from mcp import Client, StdioServerParameters

from client_basics.client import explore
from first_server.server import build_server
from tests.http_helpers import http_client
from transports.demo import compare_transports, raw_wire
from transports.http_harness import serve_http, server_command
from transports.serve import build_http_app
from transports.wire import post_modern

pytestmark = [pytest.mark.integration, pytest.mark.anyio]


def stdio_params() -> StdioServerParameters:
    command, args, env = server_command("--transport", "stdio")
    return StdioServerParameters(command=command, args=args, env=env)


async def test_every_transport_gives_the_in_memory_transcript() -> None:
    async with Client(build_server()) as client:
        reference = await explore(client)
    runs = await compare_transports()
    assert {name: run["transcript"] == reference for name, run in runs.items()} == {
        "stdio": True,
        "http-modern": True,
        "http-legacy": True,
        "http-legacy-stateless": True,
    }
    assert {name: (run["protocol_version"], run["session_ids"]) for name, run in runs.items()} == {
        "stdio": ("2026-07-28", 0),
        "http-modern": ("2026-07-28", 0),
        "http-legacy": ("2025-11-25", 1),
        "http-legacy-stateless": ("2025-11-25", 0),
    }


async def test_each_stdio_client_gets_its_own_server_process() -> None:
    # State lives in the subprocess: a reservation made by one client is invisible to the next.
    async with Client(stdio_params()) as first:
        assert not (await first.call_tool("reserve_book", {"book_id": "b1"})).is_error
        again = await first.call_tool("reserve_book", {"book_id": "b1"})
        assert again.is_error
    async with Client(stdio_params()) as second:
        assert not (await second.call_tool("reserve_book", {"book_id": "b1"})).is_error


async def test_http_clients_share_one_server_process() -> None:
    async with serve_http(build_http_app()) as url:
        async with http_client(url) as first:
            assert not (await first.call_tool("reserve_book", {"book_id": "b1"})).is_error
        async with http_client(url, mode="legacy") as second:
            again = await second.call_tool("reserve_book", {"book_id": "b1"})
    assert again.is_error and "already reserved" in again.content[0].text


async def test_stdio_server_survives_tool_errors_and_bad_resources() -> None:
    async with Client(stdio_params()) as client:
        assert (await client.call_tool("reserve_book", {"book_id": "zzz"})).is_error
        assert (await client.call_tool("search_books", {"query": ""})).is_error
        result = await client.call_tool("search_books", {"query": "gibson"})
    assert [b["id"] for b in result.structured_content["books"]] == ["b2"]


async def test_raw_wire_shapes() -> None:
    assert await raw_wire() == {
        "modern tools/list": {"status": 200, "session_header": False, "tools": ["search_books", "reserve_book"]},
        "legacy initialize": {"status": 200, "session_header": True},
        "legacy unknown session": {"status": 404},
    }


async def test_legacy_request_without_a_session_is_rejected() -> None:
    async with serve_http(build_http_app()) as url, httpx2.AsyncClient() as http:
        response = await http.post(
            url,
            json={"jsonrpc": "2.0", "id": 1, "method": "tools/list"},
            headers={"Accept": "application/json, text/event-stream"},
        )
    assert response.status_code == 400
    assert response.json()["error"]["message"] == "Bad Request: Missing session ID"


async def test_dns_rebinding_protection_rejects_foreign_host_headers() -> None:
    async with serve_http(build_http_app()) as url, httpx2.AsyncClient() as http:
        foreign = await post_modern(http, url, "tools/list", Host="attacker.example")
        local = await post_modern(http, url, "tools/list")
    assert (foreign.status_code, local.status_code) == (421, 200)

