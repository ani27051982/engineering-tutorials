"""Regression tests: the public surface and every demo output, pinned in golden JSON.

Author: Animesh Kumar Dubey

A failure here means something a client or a model can see has changed: a tool schema, a
description, an error text, a demo line. If the change is intended, run `make golden`
(GOLDEN_UPDATE=1) and review the diff of tests/regression/golden/ like any other code.
"""

from __future__ import annotations

from typing import Any

import pytest
from mcp import Client

from advanced_features.client import demo as advanced_demo
from client_basics.client import demo as client_demo
from first_server.server import build_server
from first_server.server import demo as first_server_demo
from mcp_security.auth import READ, WRITE, FakeAuthorizationServer, HmacTokenVerifier
from mcp_security.demo import demo as security_demo
from mcp_security.server import ScopePolicy, build_secure_server
from tests.agent_runs import agent_results
from tests.golden import assert_golden
from transports.demo import compare_transports, raw_wire

pytestmark = [pytest.mark.regression, pytest.mark.anyio]


def dump(model: Any) -> Any:
    return model.model_dump(mode="json", by_alias=True, exclude_none=True)


async def surface(client: Client) -> dict[str, Any]:
    return {
        "tools": [dump(t) for t in (await client.list_tools()).tools],
        "resources": [dump(r) for r in (await client.list_resources()).resources],
        "resource_templates": [dump(r) for r in (await client.list_resource_templates()).resource_templates],
        "prompts": [dump(p) for p in (await client.list_prompts()).prompts],
    }


async def test_first_server_surface() -> None:
    async with Client(build_server()) as client:
        assert_golden("01_server_surface", await surface(client))


async def test_first_server_demo() -> None:
    assert_golden("01_demo", await first_server_demo())


async def test_client_transcript() -> None:
    assert_golden("02_client_transcript", await client_demo())


async def test_transports_summary() -> None:
    runs = await compare_transports()
    summary = {name: {k: v for k, v in run.items() if k != "transcript"} for name, run in runs.items()}
    assert_golden("03_transports", {"runs": summary, "raw_wire": await raw_wire()})


async def test_advanced_demo() -> None:
    assert_golden("04_advanced_demo", await advanced_demo())


async def test_secure_server_surface() -> None:
    token = type("T", (), {"scopes": [READ, WRITE]})()
    server = build_secure_server(
        "http://127.0.0.1:9/mcp",
        HmacTokenVerifier(FakeAuthorizationServer()),
        policy=ScopePolicy(token_provider=lambda: token),
    )
    async with Client(server) as client:
        assert_golden("05_secure_tools", [dump(t) for t in (await client.list_tools()).tools])


async def test_security_demo() -> None:
    assert_golden("05_security_demo", await security_demo())


def test_agent_runs_and_model_facing_schemas() -> None:
    results = agent_results()
    pinned = {
        name: {k: v for k, v in result.items() if k not in {"mcp_client_version", "adapter_version"}}
        for name, result in results.items()
    }
    assert_golden("06_agent_runs", pinned)
