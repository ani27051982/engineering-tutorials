"""SDK clients wired to a respx router: no key from the environment, no network.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import anthropic
import httpx2
import openai
import respx

from fakes.bridge import RespxBridge

# A dummy key: the SDKs refuse to build a client without one. It never leaves the
# process because every request is answered by the respx router.
DUMMY_API_KEY = "dummy-key-offline-only"

# Pinned so that ANTHROPIC_BASE_URL / OPENAI_BASE_URL in a developer's shell cannot
# move requests away from the mocked routes.
ANTHROPIC_BASE_URL = "https://api.anthropic.com"
OPENAI_BASE_URL = "https://api.openai.com/v1"


def offline_anthropic(router: respx.Router, **options: Any) -> anthropic.Anthropic:
    """An ``Anthropic`` client whose every request is answered by ``router``."""
    return anthropic.Anthropic(
        api_key=DUMMY_API_KEY,
        base_url=ANTHROPIC_BASE_URL,
        http_client=httpx2.Client(transport=RespxBridge(router)),
        **options,
    )


def offline_openai(router: respx.Router, **options: Any) -> openai.OpenAI:
    """An ``OpenAI`` client whose every request is answered by ``router``."""
    return openai.OpenAI(
        api_key=DUMMY_API_KEY,
        base_url=OPENAI_BASE_URL,
        http_client=httpx2.Client(transport=RespxBridge(router)),
        **options,
    )
