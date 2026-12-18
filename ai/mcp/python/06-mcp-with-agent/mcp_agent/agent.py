"""Lesson 06: a LangGraph agent whose tools come from the MCP server via langchain-mcp-adapters.

Author: Animesh Kumar Dubey

RUNS IN THE AGENT ENVIRONMENT (requirements-agent.txt), not the main one:
langchain-mcp-adapters 0.3.2 (the newest release) requires mcp<2, while lessons 01 to 05
use mcp 2.x. So the agent process has mcp 1.x and the server process has mcp 2.x, and
they meet on the wire: the 1.x client opens a 2025-11-25 `initialize` handshake and the
2.x server answers it. That is the real-world situation too: client and server upgrade
on their own schedules, and the protocol version negotiation is what keeps them talking.

    python -m mcp_agent.agent --transport stdio --sessions persistent
    python -m mcp_agent.agent --transport stdio --sessions per-call
    python -m mcp_agent.agent --transport http --url http://127.0.0.1:8765/mcp

Prints one JSON document (tools as the model saw them, the audit log, both runs).
Environment: SERVER_PYTHON (interpreter with mcp 2.x) and SERVER_PYTHONPATH (lesson dirs)
are needed for stdio, because this process spawns the server.
"""

from __future__ import annotations

import argparse
import json
import os
from contextlib import AsyncExitStack
from importlib.metadata import version
from typing import Any

import anyio
from langchain_mcp_adapters.client import MultiServerMCPClient
from langchain_mcp_adapters.interceptors import MCPToolCallRequest
from langchain_mcp_adapters.tools import load_mcp_tools

from mcp_agent.fake_model import ScriptedToolCallingModel, library_agent_script, reserve_by_id_script
from mcp_agent.graph import build_agent, run_agent, summarise

QUESTION = "Find an available book by Ursula K. Le Guin and reserve it for me."
AUTHOR = "le guin"
ERROR_QUESTION = "Please reserve book b2."


class AuditInterceptor:
    """A langchain-mcp-adapters tool-call interceptor: sees every call before the server does.

    The same hook can rewrite args, add per-call HTTP headers (e.g. a user's bearer token),
    retry, or refuse. Here it only records, which is the least you want in production.
    """

    def __init__(self) -> None:
        self.calls: list[str] = []

    async def __call__(self, request: MCPToolCallRequest, handler: Any) -> Any:
        self.calls.append(f"{request.server_name}.{request.name}({json.dumps(request.args, sort_keys=True)})")
        return await handler(request)


def connection(transport: str, url: str | None) -> dict[str, Any]:
    if transport == "http":
        return {"transport": "streamable_http", "url": url}
    return {
        "transport": "stdio",
        "command": os.environ["SERVER_PYTHON"],
        "args": ["-m", "transports.serve", "--transport", "stdio"],
        # The stdio transport does not inherit our environment: pass what the server needs.
        "env": {"PYTHONPATH": os.environ["SERVER_PYTHONPATH"]},
    }


def describe_tools(model: ScriptedToolCallingModel) -> list[dict[str, Any]]:
    return [
        {"name": t["name"], "description": t["description"], "parameters": t["parameters"]}
        for t in sorted(model.bound_tools, key=lambda t: t["name"])
    ]


async def run(transport: str, url: str | None, sessions: str) -> dict[str, Any]:
    audit = AuditInterceptor()
    client = MultiServerMCPClient({"library": connection(transport, url)}, tool_interceptors=[audit])
    out: dict[str, Any] = {
        "mcp_client_version": version("mcp"),
        "adapter_version": version("langchain-mcp-adapters"),
        "transport": transport,
        "sessions": sessions,
        "runs": [],
    }
    async with AsyncExitStack() as stack:
        if sessions == "persistent":
            # One session (one stdio subprocess) for the whole agent: server state survives.
            session = await stack.enter_async_context(client.session("library"))
            tools = await load_mcp_tools(session, tool_interceptors=[audit], server_name="library")
        else:
            # get_tools(): the adapter opens a NEW session for every tool call. Over stdio that
            # is a new server process per call, so in-process state (our reservations) is lost.
            tools = await client.get_tools()
        # Ask twice: the second run shows whether the first reservation is still visible.
        # The third asks for a book that is on loan: the MCP tool error reaches the model
        # as ToolMessage(status="error") and the run continues instead of crashing.
        scripts = [
            (QUESTION, library_agent_script(AUTHOR)),
            (QUESTION, library_agent_script(AUTHOR)),
            (ERROR_QUESTION, reserve_by_id_script("b2")),
        ]
        for question, script in scripts:
            model = ScriptedToolCallingModel(messages=iter(script))
            agent = build_agent(model, tools)
            messages = await run_agent(agent, question)
            out["runs"].append(summarise(messages))
            out["tools"] = describe_tools(model)
    out["audit"] = audit.calls
    out["tool_metadata"] = {t.name: t.metadata for t in sorted(tools, key=lambda t: t.name)}
    return out


def main() -> None:
    parser = argparse.ArgumentParser(description="LangGraph agent over MCP (agent environment).")
    parser.add_argument("--transport", choices=["stdio", "http"], default="stdio")
    parser.add_argument("--url")
    parser.add_argument("--sessions", choices=["persistent", "per-call"], default="persistent")
    args = parser.parse_args()
    if args.transport == "http" and not args.url:
        parser.error("--url is required for --transport http")
    print(json.dumps(anyio.run(run, args.transport, args.url, args.sessions), indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
