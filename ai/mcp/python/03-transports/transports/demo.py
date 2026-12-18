"""Lesson 03: one server, one client function, four wire setups, identical answers.

Author: Animesh Kumar Dubey

Runs lesson 02's `explore()` against:
  1. stdio            - the client spawns `python -m transports.serve` and speaks over its pipes
  2. http (modern)    - Streamable HTTP, protocol 2026-07-28: one self-contained POST per request
  3. http (legacy)    - the initialize handshake: the server mints an Mcp-Session-Id
  4. http (legacy, stateless_http=True) - handshake, but no session is kept
and records the protocol version and whether the server issued an Mcp-Session-Id.
"""

from __future__ import annotations

import json
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from typing import Any

import anyio
import httpx2
from mcp import Client, StdioServerParameters
from mcp.client.streamable_http import streamable_http_client
from mcp.shared._httpx_utils import create_mcp_http_client

from client_basics.client import explore
from transports.http_harness import serve_http, server_command
from transports.serve import build_http_app
from transports.wire import post_modern


@asynccontextmanager
async def http_client_recording_sessions(url: str, mode: str, seen: set[str]) -> AsyncIterator[Client]:
    """A Client over Streamable HTTP that records every Mcp-Session-Id response header.

    Headers, auth, proxies and timeouts live on the httpx2.AsyncClient you pass in:
    `streamable_http_client` has no `headers=` argument in mcp 2.x.
    """

    async def record(response: httpx2.Response) -> None:
        if sid := response.headers.get("mcp-session-id"):
            seen.add(sid)

    http = create_mcp_http_client()  # the SDK's timeouts: 30 s, 300 s for SSE reads
    http.event_hooks["response"].append(record)
    async with http, Client(streamable_http_client(url, http_client=http), mode=mode) as client:
        yield client


async def run_stdio() -> dict[str, Any]:
    command, args, env = server_command("--transport", "stdio")
    async with Client(StdioServerParameters(command=command, args=args, env=env)) as client:
        return {"protocol_version": client.protocol_version, "session_ids": 0, "transcript": await explore(client)}


async def run_http(*, mode: str, stateless: bool) -> dict[str, Any]:
    seen: set[str] = set()
    async with serve_http(build_http_app(stateless=stateless)) as url:
        async with http_client_recording_sessions(url, mode, seen) as client:
            transcript = await explore(client)
            version = client.protocol_version
    return {"protocol_version": version, "session_ids": len(seen), "transcript": transcript}


async def raw_wire() -> dict[str, Any]:
    """The same server seen with plain HTTP: modern is sessionless, legacy mints a session."""
    legacy_init = {
        "jsonrpc": "2.0",
        "id": 1,
        "method": "initialize",
        "params": {"protocolVersion": "2025-11-25", "capabilities": {}, "clientInfo": {"name": "raw", "version": "0"}},
    }
    accept = {"Accept": "application/json, text/event-stream"}
    async with serve_http(build_http_app(json_response=True)) as url, httpx2.AsyncClient() as http:
        modern = await post_modern(http, url, "tools/list")
        init = await http.post(url, json=legacy_init, headers=accept)
        stale = await http.post(
            url,
            json={"jsonrpc": "2.0", "id": 2, "method": "tools/list"},
            headers={**accept, "Mcp-Session-Id": "not-a-real-session", "MCP-Protocol-Version": "2025-11-25"},
        )
    return {
        "modern tools/list": {
            "status": modern.status_code,
            "session_header": "mcp-session-id" in modern.headers,
            "tools": [t["name"] for t in modern.json()["result"]["tools"]],
        },
        "legacy initialize": {"status": init.status_code, "session_header": "mcp-session-id" in init.headers},
        "legacy unknown session": {"status": stale.status_code},
    }


async def compare_transports() -> dict[str, dict[str, Any]]:
    return {
        "stdio": await run_stdio(),
        "http-modern": await run_http(mode="auto", stateless=False),
        "http-legacy": await run_http(mode="legacy", stateless=False),
        "http-legacy-stateless": await run_http(mode="legacy", stateless=True),
    }


def main() -> None:
    runs = anyio.run(compare_transports)
    reference = runs["stdio"]["transcript"]
    for name, run in runs.items():
        same = "same" if run["transcript"] == reference else "DIFFERENT"
        print(f"{name:<22} protocol={run['protocol_version']}  session ids={run['session_ids']}  transcript={same}")
    print(json.dumps(anyio.run(raw_wire), indent=2))


if __name__ == "__main__":
    main()
