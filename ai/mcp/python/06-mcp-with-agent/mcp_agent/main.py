"""Lesson 06 demo launcher (main environment): server on mcp 2.x, agent on mcp 1.x.

Author: Animesh Kumar Dubey

Runs `python -m mcp_agent.agent` with the AGENT_PYTHON interpreter (the environment built
from requirements-agent.txt, `make agent-venv`) three times:
  stdio + one persistent session, stdio + a new session per tool call, Streamable HTTP.
For HTTP this process serves the lesson 01 server on a free local port.
"""

from __future__ import annotations

import json
import os
import shutil
import sys
from pathlib import Path
from typing import Any

import anyio

from transports.http_harness import lesson_pythonpath, serve_http
from transports.serve import build_http_app

LESSON_DIR = Path(__file__).resolve().parents[1]
DEFAULT_AGENT_PYTHON = LESSON_DIR.parent / ".venv-agent" / "bin" / "python"


def agent_python() -> str:
    """The agent interpreter: $AGENT_PYTHON, else ../.venv-agent/bin/python."""
    candidate = os.environ.get("AGENT_PYTHON") or str(DEFAULT_AGENT_PYTHON)
    resolved = shutil.which(candidate) or (candidate if Path(candidate).exists() else None)
    if resolved is None:
        raise SystemExit(
            f"Agent interpreter not found ({candidate}). Lesson 06 needs a second environment "
            "because langchain-mcp-adapters requires mcp<2: run `make agent-venv`, or set AGENT_PYTHON."
        )
    return resolved


async def run_agent_process(*args: str) -> dict[str, Any]:
    env = {
        **os.environ,
        "PYTHONPATH": str(LESSON_DIR),  # only lesson 06 on the agent's path: no mcp 2.x code there
        "SERVER_PYTHON": sys.executable,  # the agent spawns the server with OUR interpreter
        "SERVER_PYTHONPATH": lesson_pythonpath(),
    }
    result = await anyio.run_process([agent_python(), "-m", "mcp_agent.agent", *args], env=env, check=False)
    if result.returncode != 0:
        raise RuntimeError(f"agent failed ({result.returncode}):\n{result.stderr.decode()}")
    return json.loads(result.stdout)


async def run_all() -> dict[str, dict[str, Any]]:
    out = {
        "stdio-persistent": await run_agent_process("--transport", "stdio", "--sessions", "persistent"),
        "stdio-per-call": await run_agent_process("--transport", "stdio", "--sessions", "per-call"),
    }
    async with serve_http(build_http_app()) as url:
        out["http-per-call"] = await run_agent_process("--transport", "http", "--url", url, "--sessions", "per-call")
    return out


def main() -> None:
    results = anyio.run(run_all)
    first = next(iter(results.values()))
    print(f"agent side: mcp {first['mcp_client_version']}, langchain-mcp-adapters {first['adapter_version']}")
    print(f"tools offered to the model: {[t['name'] for t in first['tools']]}")
    for name, result in results.items():
        print(f"\n== {name}")
        for i, run in enumerate(result["runs"], start=1):
            print(f"  run {i}: {run[-1]}")


if __name__ == "__main__":
    main()
