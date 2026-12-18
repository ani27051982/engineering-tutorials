"""Integration tests for lesson 04: every advanced feature over a real Streamable HTTP server.

Author: Animesh Kumar Dubey

In memory, sampling and elicitation never leave the process. Over HTTP the 2026-07-28 leg
returns InputRequiredResult and retries the POST, while the legacy leg pushes server-to-
client requests on an SSE stream. Both must give the same answers.
"""

from __future__ import annotations

import anyio
import pytest

from advanced_features.client import FAKE_MODEL_NAME, Recorder, ScriptedUser, fake_sampling_callback
from advanced_features.server import build_advanced_server
from tests.http_helpers import http_client
from transports.http_harness import serve_http

pytestmark = [pytest.mark.integration, pytest.mark.anyio]


@pytest.mark.parametrize("mode", ["auto", "legacy"])
async def test_advanced_features_over_http(mode: str) -> None:
    server, ops = build_advanced_server()
    user, recorder = ScriptedUser(), Recorder()
    async with serve_http(server.streamable_http_app()) as url:
        async with http_client(
            url,
            mode=mode,
            sampling_callback=fake_sampling_callback,
            elicitation_callback=user,
            logging_callback=recorder.on_log,
            log_level="info",
        ) as client:
            blurb = await client.call_tool("write_blurb", {"book_id": "b1"})
            waitlist = await client.call_tool("join_waitlist", {"book_id": "b2"})
            index = await client.call_tool("rebuild_index", {}, progress_callback=recorder.on_progress)
            with anyio.move_on_after(0.3):
                await client.call_tool("export_catalogue", {"delay_per_book": 1.0})
            with anyio.fail_after(5):
                while ops.exports_cleaned_up < 1:
                    await anyio.sleep(0.01)
            after = await client.call_tool("search_books", {"query": "dune"})
    assert blurb.structured_content["model"] == FAKE_MODEL_NAME
    assert waitlist.structured_content == {"book_id": "b2", "status": "joined", "position": 1}
    assert user.asked == ["'Neuromancer' is out. Join the waiting list?"]
    assert index.structured_content == {"indexed": 6}
    assert [p for p, _, _ in recorder.progress] == [1, 2, 3, 4, 5, 6]
    assert ("info", "index rebuilt: 6 books") in recorder.logs
    assert (ops.exports_started, ops.exports_finished, ops.exports_cleaned_up) == (1, 0, 1)
    assert after.structured_content["total"] == 1  # the connection outlived the cancellation


async def test_two_http_clients_get_their_own_elicitations() -> None:
    server, ops = build_advanced_server()
    alice, bob = ScriptedUser(content={"confirm": True, "contact": "email"}), ScriptedUser(action="decline")
    async with serve_http(server.streamable_http_app()) as url:
        async with http_client(url, elicitation_callback=alice) as a, http_client(url, elicitation_callback=bob) as b:
            results = {}

            async def call(name, client):
                results[name] = (await client.call_tool("join_waitlist", {"book_id": "b6"})).structured_content

            async with anyio.create_task_group() as tg:
                tg.start_soon(call, "alice", a)
                tg.start_soon(call, "bob", b)
    assert results == {
        "alice": {"book_id": "b6", "status": "joined", "position": 1},
        "bob": {"book_id": "b6", "status": "declined", "position": None},
    }
    assert len(alice.asked) == len(bob.asked) == 1
    assert ops.waitlist == {"b6": ["email"]}
