"""Integration tests for lesson 06: the real adapter, a real subprocess, a real server.

Author: Animesh Kumar Dubey

Three agent processes (mcp 1.x client) talk to the lesson 01 server (mcp 2.x): over stdio
with one persistent session, over stdio with a session per tool call, and over HTTP.
"""

from __future__ import annotations

import pytest

from tests.agent_runs import agent_results

pytestmark = pytest.mark.integration

FOUND = [
    "human: Find an available book by Ursula K. Le Guin and reserve it for me.",
    "ai -> search_books(available_only=True, query='le guin')",
    "tool[search_books] success: books=b3",
    "ai -> reserve_book(book_id='b3')",
    "tool[reserve_book] success: book_id=b3,status=reserved,title=The Left Hand of Darkness",
    "ai: Reserved 'The Left Hand of Darkness' (b3) for you.",
]
NOTHING_LEFT = "ai: Sorry, nothing matching 'le guin' is available right now."


def test_agent_runs_on_an_mcp_1x_client_against_the_2x_server() -> None:
    for result in agent_results().values():
        assert result["mcp_client_version"].startswith("1.")
        assert result["adapter_version"] == "0.3.2"


def test_tools_reach_the_model_with_their_mcp_schemas() -> None:
    tools = {t["name"]: t for t in agent_results()["stdio-persistent"]["tools"]}
    assert sorted(tools) == ["reserve_book", "search_books"]
    params = tools["search_books"]["parameters"]
    assert params["required"] == ["query"]
    assert params["properties"]["limit"]["maximum"] == 20


def test_persistent_session_keeps_server_state() -> None:
    runs = agent_results()["stdio-persistent"]["runs"]
    assert runs[0] == FOUND
    assert runs[1][-1] == NOTHING_LEFT


def test_session_per_call_over_stdio_loses_state() -> None:
    # The gotcha: MultiServerMCPClient.get_tools() opens a session per call, and over stdio
    # a session is a fresh server process. The second run reserves the "same" book again.
    runs = agent_results()["stdio-per-call"]["runs"]
    assert runs[0] == FOUND
    assert runs[1] == FOUND


def test_session_per_call_over_http_shares_the_server_process() -> None:
    runs = agent_results()["http-per-call"]["runs"]
    assert runs[0] == FOUND
    assert runs[1][-1] == NOTHING_LEFT


def test_tool_errors_become_error_tool_messages() -> None:
    for result in agent_results().values():
        error_run = result["runs"][2]
        assert error_run[2].startswith("tool[reserve_book] error:")
        assert error_run[-1] == (
            "ai: I could not reserve it. The library said: Error executing tool reserve_book: "
            "'Neuromancer' (b2) is already reserved or on loan."
        )


def test_interceptor_audits_every_call() -> None:
    audit = agent_results()["stdio-persistent"]["audit"]
    assert audit == [
        'library.search_books({"available_only": true, "query": "le guin"})',
        'library.reserve_book({"book_id": "b3"})',
        'library.search_books({"available_only": true, "query": "le guin"})',
        'library.reserve_book({"book_id": "b2"})',
    ]
