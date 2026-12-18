"""Integration tests for lesson 05: bearer auth and scopes on a real HTTP server.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import time

import httpx2
import pytest
from mcp import MCPError

from mcp_security.auth import READ, WRITE, FakeAuthorizationServer, HmacTokenVerifier
from mcp_security.demo import auth_and_scopes, http_status
from mcp_security.server import build_secure_app
from tests.http_helpers import http_client
from transports.http_harness import serve_http_for
from transports.wire import post_modern

pytestmark = [pytest.mark.integration, pytest.mark.anyio]


@pytest.fixture
def idp() -> FakeAuthorizationServer:
    return FakeAuthorizationServer()


@pytest.fixture
def verifier(idp: FakeAuthorizationServer) -> HmacTokenVerifier:
    return HmacTokenVerifier(idp)


async def test_status_matrix_and_scope_enforcement() -> None:
    out = await auth_and_scopes()
    assert out["http_status"] == {
        "no token": 401,
        "forged signature": 401,
        "expired": 401,
        "wrong audience": 401,
        "no read scope": 403,
        "valid reader token": 200,
    }
    assert out["reader"]["tools"] == ["search_books"]
    assert out["reader"]["reserve_book"].startswith("insufficient_scope")
    assert out["librarian"] == {"tools": ["search_books", "reserve_book", "suggest_purchase"], "reserve_book": "reserved"}


async def test_401_points_clients_at_protected_resource_metadata(idp, verifier) -> None:
    async with serve_http_for(lambda url: build_secure_app(url, verifier)) as url, httpx2.AsyncClient() as http:
        unauthenticated = await post_modern(http, url, "tools/list")
        metadata_url = unauthenticated.headers["www-authenticate"].split('resource_metadata="')[1].rstrip('"')
        metadata = (await http.get(metadata_url)).json()
    assert unauthenticated.status_code == 401
    assert unauthenticated.headers["www-authenticate"].startswith('Bearer error="invalid_token"')
    assert metadata_url.endswith("/.well-known/oauth-protected-resource/mcp")
    assert metadata["resource"] == url
    assert metadata["authorization_servers"] == ["https://auth.library.example/"]
    assert metadata["scopes_supported"] == [READ]


async def test_403_names_the_missing_scope(idp, verifier) -> None:
    async with serve_http_for(lambda url: build_secure_app(url, verifier)) as url, httpx2.AsyncClient() as http:
        token = idp.issue(client_id="x", subject="eve", scopes=["profile"], audience=url)
        response = await post_modern(http, url, "tools/list", Authorization=f"Bearer {token}")
    assert response.status_code == 403
    assert 'error="insufficient_scope"' in response.headers["www-authenticate"]
    assert response.json() == {"error": "insufficient_scope", "error_description": "Required scope: catalogue:read"}


async def test_token_is_checked_on_every_request(idp, verifier) -> None:
    # A token that expires mid-session is refused on the next request: no session-level trust.
    now = [time.time()]
    clock = lambda: now[0]  # noqa: E731
    idp.clock = clock
    verifier.clock = clock
    async with serve_http_for(lambda url: build_secure_app(url, verifier)) as url:
        token = idp.issue(client_id="desk", subject="bob", scopes=[READ, WRITE], audience=url, ttl=60)
        async with http_client(url, headers={"Authorization": f"Bearer {token}"}) as client:
            assert len((await client.list_tools()).tools) == 3
            now[0] += 3600
            with pytest.raises(MCPError):
                await client.list_tools()
        assert await http_status(url, token) == 401
    assert "expired" in verifier.rejected


async def test_scopes_are_per_client_on_the_same_server(idp, verifier) -> None:
    async with serve_http_for(lambda url: build_secure_app(url, verifier)) as url:
        reader = idp.issue(client_id="kiosk", subject="alice", scopes=[READ], audience=url)
        librarian = idp.issue(client_id="desk", subject="bob", scopes=[READ, WRITE], audience=url)
        async with (
            http_client(url, headers={"Authorization": f"Bearer {reader}"}) as kiosk,
            http_client(url, headers={"Authorization": f"Bearer {librarian}"}, mode="legacy") as desk,
        ):
            assert not (await desk.call_tool("reserve_book", {"book_id": "b4"})).is_error
            with pytest.raises(MCPError) as caught:
                await kiosk.call_tool("reserve_book", {"book_id": "b5"})
            found = await kiosk.call_tool("search_books", {"query": "foundation"})
    assert caught.value.error.data == {"required_scope": WRITE}
    assert found.structured_content["books"][0]["available"] is False
