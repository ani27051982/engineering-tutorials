"""Unit tests for lesson 04: sampling, elicitation, progress, logging and cancellation.

Author: Animesh Kumar Dubey

Every test runs in both protocol eras: "auto" negotiates 2026-07-28 (resolvers answered via
multi-round-trip input requests) and "legacy" pins 2025-11-25 (server-to-client requests).
The tool code is the same; only the wire differs, and these tests prove the outcome does not.
"""

from __future__ import annotations

from typing import Any

import anyio
import pytest
from mcp import Client, MCPError
from mcp.types import CreateMessageRequestParams

from advanced_features.client import (
    FAKE_MODEL_NAME,
    Recorder,
    ScriptedUser,
    fake_sampling_callback,
    make_client,
    manual_round_trip,
)
from advanced_features.server import OpsState, build_advanced_server

pytestmark = [pytest.mark.unit, pytest.mark.anyio]

MODES = ["auto", "legacy"]


@pytest.fixture(params=MODES)
def mode(request: pytest.FixtureRequest) -> str:
    return request.param


async def test_sampling_sends_a_stable_request_and_uses_the_reply(mode: str) -> None:
    seen: list[CreateMessageRequestParams] = []

    async def capturing(context: Any, params: CreateMessageRequestParams) -> Any:
        seen.append(params)
        return await fake_sampling_callback(context, params)

    server, _ = build_advanced_server()
    async with Client(server, mode=mode, sampling_callback=capturing) as client:
        result = await client.call_tool("write_blurb", {"book_id": "b1"})
    assert result.structured_content == {
        "book_id": "b1",
        "blurb": "'Dune' by Frank Herbert (1965): a classic that rewards every reader who picks it up.",
        "model": FAKE_MODEL_NAME,
    }
    assert len(seen) == 1
    assert seen[0].system_prompt == "You write short, spoiler-free library blurbs."
    assert seen[0].max_tokens == 80
    assert seen[0].temperature == 0.0


async def test_sampling_without_the_capability_is_a_protocol_error(mode: str) -> None:
    server, _ = build_advanced_server()
    async with Client(server, mode=mode) as client:
        with pytest.raises(MCPError) as caught:
            await client.call_tool("write_blurb", {"book_id": "b1"})
    assert "sampling capability" in caught.value.error.message


async def test_resolver_errors_surface_as_tool_errors_before_any_sampling(mode: str) -> None:
    calls: list[Any] = []

    async def never(context: Any, params: Any) -> Any:  # pragma: no cover - must not run
        calls.append(params)
        raise AssertionError("sampling must not happen for an unknown book")

    server, _ = build_advanced_server()
    async with Client(server, mode=mode, sampling_callback=never) as client:
        result = await client.call_tool("write_blurb", {"book_id": "nope"})
    assert result.is_error and "No book with id 'nope'" in result.content[0].text
    assert calls == []


@pytest.mark.parametrize(
    ("action", "content", "status", "position"),
    [
        ("accept", {"confirm": True, "contact": "sms"}, "joined", 1),
        ("accept", {"confirm": False}, "not joined", None),
        ("decline", None, "declined", None),
        ("cancel", None, "cancelled", None),
    ],
)
async def test_elicitation_outcomes(mode: str, action: str, content: Any, status: str, position: Any) -> None:
    server, ops = build_advanced_server()
    user = ScriptedUser(action=action, content=content or {})
    async with make_client(server, user=user, recorder=Recorder(), mode=mode) as client:
        result = await client.call_tool("join_waitlist", {"book_id": "b2"})
    assert result.structured_content == {"book_id": "b2", "status": status, "position": position}
    assert user.asked == ["'Neuromancer' is out. Join the waiting list?"]  # asked exactly once
    assert ops.waitlist == ({"b2": ["sms"]} if status == "joined" else {})


async def test_elicitation_is_skipped_when_the_book_is_available(mode: str) -> None:
    server, _ = build_advanced_server()
    user = ScriptedUser()
    async with make_client(server, user=user, recorder=Recorder(), mode=mode) as client:
        result = await client.call_tool("join_waitlist", {"book_id": "b1"})
    assert result.is_error
    assert "'Dune' is available; call reserve_book instead." in result.content[0].text
    assert user.asked == []


async def test_elicitation_content_is_validated_against_the_schema(mode: str) -> None:
    server, ops = build_advanced_server()
    user = ScriptedUser(content={"confirm": "maybe"})
    async with make_client(server, user=user, recorder=Recorder(), mode=mode) as client:
        result = await client.call_tool("join_waitlist", {"book_id": "b6"})
    assert result.is_error and "does not match the requested schema" in result.content[0].text
    assert ops.waitlist == {}


async def test_elicitation_without_the_capability_is_a_protocol_error(mode: str) -> None:
    server, _ = build_advanced_server()
    async with Client(server, mode=mode) as client:
        with pytest.raises(MCPError) as caught:
            await client.call_tool("join_waitlist", {"book_id": "b2"})
    assert "elicitation capability" in caught.value.error.message


async def test_waitlist_positions_accumulate(mode: str) -> None:
    server, ops = build_advanced_server(state=OpsState(waitlist={"b2": ["email"]}))
    async with make_client(server, user=ScriptedUser(), recorder=Recorder(), mode=mode) as client:
        result = await client.call_tool("join_waitlist", {"book_id": "b2"})
    assert result.structured_content["position"] == 2
    assert ops.waitlist == {"b2": ["email", "sms"]}


async def test_progress_is_per_call_and_strictly_increasing(mode: str) -> None:
    server, _ = build_advanced_server()
    recorder = Recorder()
    async with make_client(server, user=ScriptedUser(), recorder=recorder, mode=mode) as client:
        result = await client.call_tool("rebuild_index", {}, progress_callback=recorder.on_progress)
        await client.call_tool("rebuild_index", {})  # no callback: no progress recorded
    assert result.structured_content == {"indexed": 6}
    assert [p for p, _, _ in recorder.progress] == [1, 2, 3, 4, 5, 6]
    assert {t for _, t, _ in recorder.progress} == {6}
    assert recorder.progress[0][2] == "indexed b1"


async def test_modern_logging_needs_an_opt_in_and_honours_the_level() -> None:
    server, _ = build_advanced_server()
    silent = Recorder()
    async with Client(server, logging_callback=silent.on_log) as client:
        await client.call_tool("rebuild_index", {})
    assert silent.logs == []

    server, _ = build_advanced_server()
    opted_in = Recorder()
    async with make_client(server, user=ScriptedUser(), recorder=opted_in) as client:
        await client.call_tool("rebuild_index", {})
    assert opted_in.logs == [("info", "index rebuilt: 6 books")]


@pytest.mark.parametrize("opt_in", [False, True])
async def test_legacy_logging_is_not_filtered_by_level(opt_in: bool) -> None:
    # Gotcha (observed with mcp 2.3.0): on a 2025-11-25 connection the server pushes every
    # notifications/message, opt-in or not, so a legacy host must filter levels itself.
    server, _ = build_advanced_server()
    recorder = Recorder()
    if opt_in:
        client = make_client(server, user=ScriptedUser(), recorder=recorder, mode="legacy")
    else:
        client = Client(server, mode="legacy", logging_callback=recorder.on_log)
    async with client:
        await client.call_tool("rebuild_index", {})
    assert [level for level, _ in recorder.logs] == ["info", "debug"]


async def test_cancelling_a_call_runs_the_servers_cleanup(mode: str) -> None:
    server, ops = build_advanced_server()
    async with make_client(server, user=ScriptedUser(), recorder=Recorder(), mode=mode) as client:
        with anyio.move_on_after(0.2):
            await client.call_tool("export_catalogue", {"delay_per_book": 1.0})
        with anyio.fail_after(5):
            while ops.exports_cleaned_up < 1:
                await anyio.sleep(0.01)
        # the session is still usable after a cancelled request
        quick = await client.call_tool("export_catalogue", {})
    assert quick.structured_content == {"exported": 6}
    assert (ops.exports_started, ops.exports_finished, ops.exports_cleaned_up) == (2, 1, 2)
    assert ops.open_export_handles == set()


async def test_a_request_timeout_is_an_error_and_also_cancels_the_server(mode: str) -> None:
    server, ops = build_advanced_server()
    async with make_client(server, user=ScriptedUser(), recorder=Recorder(), mode=mode) as client:
        with pytest.raises(MCPError) as caught:
            await client.call_tool("export_catalogue", {"delay_per_book": 1.0}, read_timeout_seconds=0.2)
        with anyio.fail_after(5):
            while ops.exports_cleaned_up < 1:
                await anyio.sleep(0.01)
    assert caught.value.error.code == -32001
    assert ops.exports_finished == 0


async def test_export_delay_is_validated() -> None:
    server, ops = build_advanced_server()
    async with Client(server) as client:
        result = await client.call_tool("export_catalogue", {"delay_per_book": 60})
    assert result.is_error
    assert ops.exports_started == 0  # validation happens before the function runs


async def test_manual_round_trip_exposes_the_modern_wire_shape() -> None:
    server, ops = build_advanced_server()
    async with make_client(server, user=ScriptedUser(), recorder=Recorder()) as client:
        report = await manual_round_trip(client, "b6")
    assert report["first_round"] == "InputRequiredResult"
    assert report["request_methods"] == ["elicitation/create"]
    assert report["input_request_keys"] == ["advanced_features.server:build_advanced_server.<locals>.ask_waitlist"]
    assert report["state_is_opaque"] is True
    assert report["final"] == {"book_id": "b6", "status": "joined", "position": 1}
    assert ops.waitlist == {"b6": ["email"]}
