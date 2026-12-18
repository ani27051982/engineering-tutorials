"""Load recorded-shape JSON fixtures and turn event lists into SSE bytes.

Author: Animesh Kumar Dubey

The files under ``fakes/recordings/`` are hand-written in the exact wire shape of
the real APIs (field names, nesting, ids, usage blocks). They are not captured from
live traffic: they are stand-ins, and ``tests/regression`` validates each one
against the SDK's own response models so a shape drift fails loudly.
"""

from __future__ import annotations

import copy
import json
from functools import cache
from pathlib import Path
from typing import Any

RECORDINGS = Path(__file__).resolve().parent / "recordings"


@cache
def _load(name: str) -> Any:
    return json.loads((RECORDINGS / name).read_text(encoding="utf-8"))


def recording(name: str) -> Any:
    """A deep copy of ``recordings/<name>.json`` (copies, so tests cannot leak edits)."""
    return copy.deepcopy(_load(f"{name}.json"))


def recording_jsonl(name: str) -> bytes:
    """The raw bytes of ``recordings/<name>.jsonl`` (batch result files)."""
    return (RECORDINGS / f"{name}.jsonl").read_bytes()


def sse(events: list[dict[str, Any]]) -> bytes:
    """Encode events as ``text/event-stream``: an ``event:`` line naming the type,
    a single-line ``data:`` JSON payload, and a blank line. Both Anthropic and the
    OpenAI Responses API stream exactly this framing."""
    chunks = [
        f"event: {event['type']}\ndata: {json.dumps(event, separators=(',', ':'))}\n\n"
        for event in events
    ]
    return "".join(chunks).encode("utf-8")
