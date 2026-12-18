"""Unit tests for lesson 03 (transports): app construction and the raw wire format.

Author: Animesh Kumar Dubey

Anything that opens a socket or a subprocess is an integration test; these stay in-process.
"""

from __future__ import annotations

import os

import pytest
from starlette.applications import Starlette

from transports.http_harness import LESSON_DIRS, bind_free_port, server_command
from transports.serve import build_http_app
from transports.wire import MODERN, modern_request

pytestmark = pytest.mark.unit


def test_http_app_mounts_the_mcp_endpoint() -> None:
    app = build_http_app()
    assert isinstance(app, Starlette)
    assert "/mcp" in [getattr(r, "path", None) for r in app.routes]


def test_server_command_passes_pythonpath_explicitly() -> None:
    command, args, env = server_command("--transport", "stdio")
    assert args == ["-m", "transports.serve", "--transport", "stdio"]
    # The stdio client gives the child only an allow-listed environment.
    assert env["PYTHONPATH"].split(os.pathsep) == LESSON_DIRS
    assert len(LESSON_DIRS) == 6


def test_modern_request_carries_version_and_method_twice() -> None:
    headers, body = modern_request("tools/call", {"name": "search_books"})
    assert headers["MCP-Protocol-Version"] == MODERN
    assert headers["Mcp-Method"] == body["method"] == "tools/call"
    assert body["params"]["_meta"]["io.modelcontextprotocol/protocolVersion"] == MODERN
    assert body["params"]["name"] == "search_books"


def test_bind_free_port_gives_a_real_port() -> None:
    sock = bind_free_port()
    try:
        host, port = sock.getsockname()
        assert host == "127.0.0.1" and port > 0
    finally:
        sock.close()
