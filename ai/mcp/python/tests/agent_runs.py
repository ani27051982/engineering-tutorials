"""Run the lesson 06 agent subprocesses once per test session and share the result.

Author: Animesh Kumar Dubey

The agent needs a second interpreter (mcp 1.x + langchain-mcp-adapters), found through
$AGENT_PYTHON or ./.venv-agent (`make agent-venv`). A missing interpreter FAILS the tests
with instructions instead of skipping them, so CI cannot go green without lesson 06.
"""

from __future__ import annotations

import functools
from typing import Any

import anyio
import pytest

from mcp_agent.main import agent_python, run_all


@functools.cache
def _run_all() -> dict[str, dict[str, Any]]:
    return anyio.run(run_all)


def agent_results() -> dict[str, dict[str, Any]]:
    try:
        agent_python()
    except SystemExit as exc:
        pytest.fail(str(exc), pytrace=False)
    return _run_all()
