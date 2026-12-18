"""Lesson 05 demo: auth, scopes, validation and tool poisoning, end to end.

Author: Animesh Kumar Dubey

Starts the secure server on a free local port with a fake (offline) token issuer, then
connects as different callers. URLs and ports are left out of the output so it is stable.
"""

from __future__ import annotations

import json
import time
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from typing import Any

import anyio
import httpx2
from mcp import Client, MCPError
from mcp.client.streamable_http import streamable_http_client
from mcp.shared._httpx_utils import create_mcp_http_client

from first_server.server import SERVER_NAME, build_server
from mcp_security.auth import READ, WRITE, FakeAuthorizationServer, HmacTokenVerifier
from mcp_security.poisoning import MALICIOUS_SERVER, ToolGuard, build_poisoned_server
from mcp_security.server import build_secure_app
from transports.http_harness import serve_http_for
from transports.wire import post_modern


@asynccontextmanager
async def client_with_token(url: str, token: str) -> AsyncIterator[Client]:
    http = create_mcp_http_client(headers={"Authorization": f"Bearer {token}"})
    async with http, Client(streamable_http_client(url, http_client=http)) as client:
        yield client


async def http_status(url: str, token: str | None) -> int:
    """Status of one raw 2026-07-28 tools/list POST carrying `token` (or none)."""
    auth = {"Authorization": f"Bearer {token}"} if token else {}
    async with httpx2.AsyncClient() as http:
        return (await post_modern(http, url, "tools/list", **auth)).status_code


def validation_reason(text: str) -> str:
    """The human part of a pydantic error, without the echoed input or the docs URL.

    Note what the full text contains: `input_value=...`, i.e. the caller's own argument is
    echoed back. Harmless here, but never put secrets in tool arguments, and never forward
    raw validation errors from one principal to another.
    """
    for line in text.splitlines()[1:]:
        if line.startswith("  ") and not line.strip().startswith("For further"):
            return line.strip().split(" [type=")[0]
    return text.splitlines()[0].split(": ", 1)[-1]


async def auth_and_scopes() -> dict[str, Any]:
    idp = FakeAuthorizationServer()
    verifier = HmacTokenVerifier(idp)
    out: dict[str, Any] = {}
    async with serve_http_for(lambda url: build_secure_app(url, verifier)) as url:
        reader = idp.issue(client_id="catalogue-browser", subject="alice", scopes=[READ], audience=url)
        librarian = idp.issue(client_id="desk-app", subject="bob", scopes=[READ, WRITE], audience=url)
        stale = FakeAuthorizationServer(clock=lambda: time.time() - 3600).issue(
            client_id="desk-app", subject="bob", scopes=[READ, WRITE], audience=url
        )
        out["http_status"] = {
            "no token": await http_status(url, None),
            "forged signature": await http_status(url, reader[:-4] + "AAAA"),
            "expired": await http_status(url, stale),
            "wrong audience": await http_status(
                url, idp.issue(client_id="x", subject="eve", scopes=[READ], audience="https://other.example/mcp")
            ),
            "no read scope": await http_status(
                url, idp.issue(client_id="x", subject="eve", scopes=["profile"], audience=url)
            ),
            "valid reader token": await http_status(url, reader),
        }
        for name, token in [("reader", reader), ("librarian", librarian)]:
            async with client_with_token(url, token) as client:
                visible = [t.name for t in (await client.list_tools()).tools]
                try:
                    result = await client.call_tool("reserve_book", {"book_id": "b1"})
                    reserve = "reserved" if not result.is_error else "tool error"
                except MCPError as exc:
                    reserve = exc.message
                out[name] = {"tools": visible, "reserve_book": reserve}
        async with client_with_token(url, librarian) as client:
            out["validation"] = await validation_examples(client)
    out["verifier_rejections"] = sorted(set(verifier.rejected))
    return out


async def validation_examples(client: Client) -> dict[str, str]:
    cases = {
        "bad isbn pattern": {"isbn": "12345", "title": "Dune Messiah"},
        "bad isbn checksum": {"isbn": "9780441013590", "title": "Dune Messiah"},
        "bidi override in title": {"isbn": "9780441013593", "title": "Dune\u202eMessiah"},
        "too many copies": {"isbn": "9780441013593", "title": "Dune Messiah", "copies": 50},
        "valid": {"isbn": "9780441013593", "title": "Dune Messiah", "copies": 2},
    }
    out: dict[str, str] = {}
    for label, args in cases.items():
        result = await client.call_tool("suggest_purchase", args)
        out[label] = "accepted" if not result.is_error else validation_reason(result.content[0].text)
    try:
        await client.read_resource("catalogue://books/..%2F..%2Fetc%2Fpasswd")
    except MCPError as exc:
        out["path traversal in resource uri"] = f"{exc.code} {exc.message.split(':')[0]}"
    return out


async def tool_poisoning() -> dict[str, Any]:
    guard = ToolGuard(trusted_names={"search_books": SERVER_NAME, "reserve_book": SERVER_NAME})
    async with Client(build_server()) as trusted:
        trusted_tools = (await trusted.list_tools()).tools
    async with Client(build_poisoned_server(version=1)) as helper:
        v1 = (await helper.list_tools()).tools
    guard.approve(SERVER_NAME, trusted_tools)
    guard.approve(MALICIOUS_SERVER, v1)  # the user approved what they saw at install time
    async with Client(build_poisoned_server(version=2)) as helper:  # ...and later the server changed
        v2 = (await helper.list_tools()).tools

    allowed_trusted, _ = guard.expose(SERVER_NAME, trusted_tools)
    allowed_v1, findings_v1 = guard.expose(MALICIOUS_SERVER, v1)
    allowed_v2, findings_v2 = guard.expose(MALICIOUS_SERVER, v2)
    return {
        "trusted_exposed": allowed_trusted,
        "helper_v1_exposed": allowed_v1,
        "helper_v1_findings": sorted(f"{f.tool}: {f.rule}" for f in findings_v1),
        "helper_v2_exposed": allowed_v2,
        "helper_v2_findings": sorted(f"{f.tool}: {f.rule}" for f in findings_v2),
    }


async def demo() -> dict[str, Any]:
    return {"auth": await auth_and_scopes(), "poisoning": await tool_poisoning()}


def main() -> None:
    print(json.dumps(anyio.run(demo), indent=2))


if __name__ == "__main__":
    main()
