"""Run an ASGI app on a real local TCP port for the duration of an `async with` block.

Author: Animesh Kumar Dubey

Used by the lesson 03 demo and by every HTTP integration test (lessons 03 to 06).
We bind port 0 ourselves (the OS picks a free port), learn the port from the socket, and
hand that socket to uvicorn: no guessed port, no bind race, parallel runs never collide.
"""

from __future__ import annotations

import os
import socket
import sys
from collections.abc import AsyncIterator, Callable
from contextlib import AbstractAsyncContextManager, asynccontextmanager
from pathlib import Path

import anyio
import uvicorn
from starlette.types import ASGIApp

ROOT = Path(__file__).resolve().parents[2]
LESSON_DIRS = sorted(str(p) for p in ROOT.iterdir() if p.is_dir() and p.name[:2].isdigit())


def lesson_pythonpath() -> str:
    """PYTHONPATH that makes every lesson package importable in a child process."""
    return os.pathsep.join(LESSON_DIRS)


def server_command(*args: str) -> tuple[str, list[str], dict[str, str]]:
    """(command, args, env) that start `python -m transports.serve ...` in a subprocess.

    The stdio client does NOT pass our environment through (only HOME, PATH and a few
    others), so PYTHONPATH must be given explicitly or the child cannot import anything.
    """
    return sys.executable, ["-m", "transports.serve", *args], {"PYTHONPATH": lesson_pythonpath()}


def bind_free_port() -> socket.socket:
    """A listening-ready socket on 127.0.0.1 with an OS-chosen free port (no guess, no race)."""
    sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.bind(("127.0.0.1", 0))
    return sock


@asynccontextmanager
async def serve_http_for(app_factory: Callable[[str], ASGIApp], *, path: str = "/mcp") -> AsyncIterator[str]:
    """Serve `app_factory(url)` on 127.0.0.1:<free port>; yield the endpoint URL.

    The factory receives the final URL before the server starts, which matters for apps
    that must know their own public address (an OAuth resource server, lesson 05).
    """
    sock = bind_free_port()
    url = f"http://127.0.0.1:{sock.getsockname()[1]}{path}"
    config = uvicorn.Config(app_factory(url), log_level="warning", lifespan="on")
    server = uvicorn.Server(config)
    async with anyio.create_task_group() as tg:
        tg.start_soon(server.serve, [sock])
        with anyio.fail_after(10):
            while not server.started:
                await anyio.sleep(0.01)
        try:
            yield url
        finally:
            server.should_exit = True
    sock.close()


def serve_http(app: ASGIApp, *, path: str = "/mcp") -> AbstractAsyncContextManager[str]:
    """Serve a ready-made ASGI app on a free local port; yield the endpoint URL."""
    return serve_http_for(lambda _url: app, path=path)
