"""Lesson 04: the client side of sampling, elicitation, progress, cancellation and logging.

Author: Animesh Kumar Dubey

The callbacks here are deterministic stand-ins for a real host:
  * `fake_sampling_callback` plays the role of the host's LLM (no provider, no API key)
  * `ScriptedUser` plays the role of a person answering an elicitation form
Passing a callback to `Client(...)` is also the capability declaration: a server may only
sample or elicit when the client declared it can answer.
"""

from __future__ import annotations

import json
from dataclasses import dataclass, field
from typing import Any

import anyio
from mcp import Client
from mcp.client import ClientRequestContext
from mcp.types import (
    CreateMessageRequestParams,
    CreateMessageResult,
    ElicitRequestFormParams,
    ElicitRequestParams,
    ElicitResult,
    ErrorData,
    InputRequiredResult,
    LoggingMessageNotificationParams,
    TextContent,
)

FAKE_MODEL_NAME = "fake-blurb-model-1"


async def fake_sampling_callback(
    context: ClientRequestContext, params: CreateMessageRequestParams
) -> CreateMessageResult:
    """Deterministic stand-in for the host's model: derives a blurb from the prompt text.

    A real host would show the request to the user (human in the loop), call its own LLM
    with its own API key, and may refuse. The server never sees credentials or picks the model.
    """
    prompt = params.messages[-1].content.text if params.messages[-1].content.type == "text" else ""
    # "Write a one-sentence blurb for 'Dune' by Frank Herbert (1965)." -> "Dune ... Frank Herbert"
    subject = prompt.split("for ", 1)[-1].rstrip(".")
    text = f"{subject}: a classic that rewards every reader who picks it up."
    return CreateMessageResult(
        role="assistant",
        content=TextContent(type="text", text=text),
        model=FAKE_MODEL_NAME,
        stop_reason="endTurn",
    )


@dataclass
class ScriptedUser:
    """Answers elicitation forms from a script: 'accept' (with content), 'decline' or 'cancel'."""

    action: str = "accept"
    content: dict[str, Any] = field(default_factory=lambda: {"confirm": True, "contact": "sms"})
    asked: list[str] = field(default_factory=list)

    async def __call__(self, context: ClientRequestContext, params: ElicitRequestParams) -> ElicitResult | ErrorData:
        if not isinstance(params, ElicitRequestFormParams):
            # URL mode: show params.url to the user; never send content back for it.
            return ElicitResult(action="decline")
        self.asked.append(params.message)
        if self.action == "accept":
            return ElicitResult(action="accept", content=self.content)
        return ElicitResult(action=self.action)


@dataclass
class Recorder:
    """Collects progress and log notifications so the demo and tests can print them."""

    progress: list[tuple[float, float | None, str | None]] = field(default_factory=list)
    logs: list[tuple[str, Any]] = field(default_factory=list)

    async def on_progress(self, progress: float, total: float | None, message: str | None) -> None:
        self.progress.append((progress, total, message))

    async def on_log(self, params: LoggingMessageNotificationParams) -> None:
        self.logs.append((params.level, params.data))


def make_client(server: Any, *, user: ScriptedUser, recorder: Recorder, mode: str = "auto") -> Client:
    return Client(
        server,
        mode=mode,
        sampling_callback=fake_sampling_callback,
        elicitation_callback=user,
        logging_callback=recorder.on_log,
        # Opt in to protocol log messages at info and above. On 2026-07-28 nothing is sent
        # without this, and the debug message the tool also emits is filtered out.
        log_level="info",
    )


async def manual_round_trip(client: Client, book_id: str) -> dict[str, Any]:
    """Drive one multi-round-trip call by hand (2026-07-28 only) to show the wire shape."""
    first = await client.session.call_tool("join_waitlist", {"book_id": book_id}, allow_input_required=True)
    assert isinstance(first, InputRequiredResult)
    keys = sorted(first.input_requests or {})
    answers = {key: ElicitResult(action="accept", content={"confirm": True, "contact": "email"}) for key in keys}
    final = await client.session.call_tool(
        "join_waitlist",
        {"book_id": book_id},  # same tool, same arguments, every leg
        input_responses=answers,
        request_state=first.request_state,  # opaque, sealed by the server: echo it verbatim
    )
    return {
        "first_round": type(first).__name__,
        "input_request_keys": keys,
        "request_methods": sorted({req.method for req in (first.input_requests or {}).values()}),
        "state_is_opaque": bool(first.request_state) and "join_waitlist" not in first.request_state,
        "final": final.structured_content,
    }


async def demo() -> dict[str, Any]:
    from advanced_features.server import build_advanced_server

    server, ops = build_advanced_server()
    user, recorder = ScriptedUser(), Recorder()
    out: dict[str, Any] = {}
    async with make_client(server, user=user, recorder=recorder) as client:
        out["protocol_version"] = client.protocol_version
        out["blurb"] = (await client.call_tool("write_blurb", {"book_id": "b1"})).structured_content
        out["waitlist"] = (await client.call_tool("join_waitlist", {"book_id": "b2"})).structured_content
        out["asked"] = user.asked
        index = await client.call_tool("rebuild_index", {}, progress_callback=recorder.on_progress)
        out["index"] = index.structured_content
        out["progress"] = [f"{p:g}/{t:g} {m}" for p, t, m in recorder.progress]
        out["logs"] = [f"{level}: {data}" for level, data in recorder.logs]
        with anyio.move_on_after(0.2):  # the client gives up: the server handler is cancelled
            await client.call_tool("export_catalogue", {"delay_per_book": 1.0})
        with anyio.fail_after(5):
            while ops.exports_cleaned_up < 1:
                await anyio.sleep(0.01)
        out["cancelled_export"] = {
            "started": ops.exports_started,
            "finished": ops.exports_finished,
            "cleaned_up": ops.exports_cleaned_up,
        }
        out["manual_round_trip"] = await manual_round_trip(client, "b6")
    return out


def main() -> None:
    print(json.dumps(anyio.run(demo), indent=2))


if __name__ == "__main__":
    main()
