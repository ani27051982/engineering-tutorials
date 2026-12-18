"""Named regressions: one test per bug met while writing these lessons.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import ast
import json
import subprocess
from pathlib import Path

import pytest
from mcp import Client, MCPError

from advanced_features import server as advanced_server_module
from first_server.server import build_server
from transports.http_harness import server_command

pytestmark = pytest.mark.regression


@pytest.mark.anyio
@pytest.mark.parametrize("mode", ["auto", "legacy"])
async def test_unknown_book_in_prompt_is_invalid_params_not_internal_error(mode: str) -> None:
    # Bug: raising ValueError in a prompt became -32603 "Internal server error" (modern) or
    # code 0 (legacy). The prompt now raises MCPError(INVALID_PARAMS) with data.
    async with Client(build_server(), mode=mode) as client:
        with pytest.raises(MCPError) as caught:
            await client.get_prompt("summarise_book", {"book_id": "nope"})
    assert caught.value.error.code == -32602
    assert caught.value.error.data == {"book_id": "nope"}


@pytest.mark.anyio
async def test_invalid_arguments_never_reach_the_tool_body() -> None:
    async with Client(build_server()) as client:
        bad = await client.call_tool("reserve_book", {"book_id": 7})
        good = await client.call_tool("reserve_book", {"book_id": "b1"})
    assert bad.is_error and not good.is_error


POSTPONED = """
from __future__ import annotations
from typing import Annotated
from mcp.server.mcpserver import MCPServer
from mcp.server.mcpserver.resolve import Resolve

def build():
    mcp = MCPServer("t")

    def local_resolver(x: int) -> int:
        return x

    @mcp.tool()
    def tool(x: int, y: Annotated[int, Resolve(local_resolver)]) -> int:
        return y

    return mcp
"""


def test_closure_resolvers_break_under_postponed_annotations() -> None:
    # Bug: with `from __future__ import annotations`, Annotated[..., Resolve(local_fn)] is a
    # string the SDK cannot evaluate (local_fn is a closure), so registering the tool raised
    # InvalidSignature. Pin the SDK behaviour, and keep lesson 04's module free of the import.
    namespace: dict = {}
    exec(compile(POSTPONED, "<postponed>", "exec"), namespace)
    with pytest.raises(Exception) as caught:
        namespace["build"]()
    assert type(caught.value).__name__ == "InvalidSignature"

    tree = ast.parse(Path(advanced_server_module.__file__).read_text(encoding="utf-8"))
    future = [a.name for n in tree.body if isinstance(n, ast.ImportFrom) and n.module == "__future__" for a in n.names]
    assert "annotations" not in future
    advanced_server_module.build_advanced_server()


def test_stdio_server_writes_only_json_rpc_to_stdout() -> None:
    # A stray print() in a stdio server corrupts the protocol stream. Logs go to stderr.
    command, args, env = server_command("--transport", "stdio")
    initialize = {
        "jsonrpc": "2.0",
        "id": 1,
        "method": "initialize",
        "params": {"protocolVersion": "2025-11-25", "capabilities": {}, "clientInfo": {"name": "raw", "version": "0"}},
    }
    proc = subprocess.run(
        [command, *args],
        input=json.dumps(initialize) + "\n",
        capture_output=True,
        text=True,
        env=env,
        timeout=30,
        check=False,
    )
    lines = [line for line in proc.stdout.splitlines() if line.strip()]
    assert lines, proc.stderr
    messages = [json.loads(line) for line in lines]
    assert all(m.get("jsonrpc") == "2.0" for m in messages)
    assert messages[0]["result"]["serverInfo"]["name"] == "library-catalogue"
