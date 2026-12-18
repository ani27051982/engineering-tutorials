"""Offline test doubles for the provider-SDK lessons (stand-ins, not real providers).

Author: Animesh Kumar Dubey

Nothing in this package talks to Anthropic or OpenAI. It gives the lessons and the
tests three things:

* ``RespxBridge``: an httpx2 transport that answers from a ``respx.Router``.
* ``recording`` / ``sse``: load hand-written JSON in the exact shape the real APIs
  return (validated against the SDK's own pydantic models by the regression suite).
* ``offline_anthropic`` / ``offline_openai``: SDK clients wired to the bridge, with a
  dummy key and a pinned base URL so environment variables cannot redirect them.
"""

from fakes.bridge import RespxBridge
from fakes.clients import (
    ANTHROPIC_BASE_URL,
    DUMMY_API_KEY,
    OPENAI_BASE_URL,
    offline_anthropic,
    offline_openai,
)
from fakes.recordings import recording, recording_jsonl, sse

__all__ = [
    "ANTHROPIC_BASE_URL",
    "DUMMY_API_KEY",
    "OPENAI_BASE_URL",
    "RespxBridge",
    "offline_anthropic",
    "offline_openai",
    "recording",
    "recording_jsonl",
    "sse",
]
