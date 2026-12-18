"""Helper for the integration suite: an SDK client over a real Streamable HTTP connection.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from typing import Any

from mcp import Client
from mcp.client.streamable_http import streamable_http_client
from mcp.shared._httpx_utils import create_mcp_http_client


@asynccontextmanager
async def http_client(url: str, *, headers: dict[str, str] | None = None, **client_kwargs: Any) -> AsyncIterator[Client]:
    """An SDK Client over Streamable HTTP; `client_kwargs` go to `Client(...)` (mode, callbacks)."""
    http = create_mcp_http_client(headers=headers)
    async with http, Client(streamable_http_client(url, http_client=http), **client_kwargs) as client:
        yield client
