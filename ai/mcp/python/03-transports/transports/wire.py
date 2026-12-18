"""What a 2026-07-28 Streamable HTTP request looks like with no SDK client in the way.

Author: Animesh Kumar Dubey

One self-contained POST: no initialize handshake, no Mcp-Session-Id. The protocol version
travels three times (header, `_meta` envelope, and implicitly in the route), the method
twice (body and `Mcp-Method` header, so proxies can route without parsing JSON). A request
without the version header is treated as a legacy client and needs a session first.
"""

from __future__ import annotations

from typing import Any

import httpx2

MODERN = "2026-07-28"


def modern_request(method: str, params: dict[str, Any] | None = None, request_id: int = 1) -> tuple[dict, dict]:
    """(headers, json body) for one modern JSON-RPC request."""
    body_params = dict(params or {})
    body_params["_meta"] = {
        "io.modelcontextprotocol/protocolVersion": MODERN,
        "io.modelcontextprotocol/clientCapabilities": {},
    }
    headers = {
        "Accept": "application/json, text/event-stream",
        "MCP-Protocol-Version": MODERN,
        "Mcp-Method": method,
    }
    return headers, {"jsonrpc": "2.0", "id": request_id, "method": method, "params": body_params}


async def post_modern(
    http: httpx2.AsyncClient, url: str, method: str, params: dict[str, Any] | None = None, **extra_headers: str
) -> httpx2.Response:
    headers, body = modern_request(method, params)
    return await http.post(url, json=body, headers={**headers, **extra_headers})
