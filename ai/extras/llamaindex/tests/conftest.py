"""Shared fixtures and suite hygiene for the LlamaIndex lessons.

Author: Animesh Kumar Dubey

* Every test carries exactly one suite marker that matches its folder.
* Sockets are blocked, except connections to the Postgres host and port in
  ``PGVECTOR_URL`` (lesson 04). A test that relies on ``Settings.llm`` or
  ``Settings.embed_model`` defaults (OpenAI) fails instead of calling out.
* ``pg_url`` gives the database URL or skips the test when it is not set.
"""

from __future__ import annotations

import os
import socket
from pathlib import Path

import pytest
from sqlalchemy.engine import make_url

SUITES = ("unit", "integration", "regression")
TESTS_DIR = Path(__file__).resolve().parent
PG_ENV = "PGVECTOR_URL"


class NetworkBlocked(RuntimeError):
    """A test tried to open a network connection it was not allowed to."""


def pytest_collection_modifyitems(config: pytest.Config, items: list[pytest.Item]) -> None:
    problems = []
    for item in items:
        marks = [m.name for m in item.iter_markers() if m.name in SUITES]
        suite = Path(str(item.fspath)).resolve().relative_to(TESTS_DIR).parts[0]
        if len(marks) != 1 or marks[0] != suite:
            problems.append(f"{item.nodeid}: markers {marks}, suite folder {suite!r}")
    if problems:
        raise pytest.UsageError("bad suite markers:\n" + "\n".join(problems))


def _allowed_endpoint() -> tuple[str | None, int | None]:
    url = os.environ.get(PG_ENV)
    if not url:
        return None, None
    parsed = make_url(url)
    return parsed.host, parsed.port or 5432


@pytest.fixture(autouse=True)
def no_network(monkeypatch: pytest.MonkeyPatch) -> None:
    host, port = _allowed_endpoint()
    real_connect, real_getaddrinfo = socket.socket.connect, socket.getaddrinfo

    def guarded_getaddrinfo(name, *args, **kwargs):
        if host is not None and name == host:
            return real_getaddrinfo(name, *args, **kwargs)
        raise NetworkBlocked(f"name lookup attempted: {name!r}")

    def guarded_connect(sock, address):
        if sock.family == socket.AF_UNIX or (port is not None and isinstance(address, tuple) and address[1] == port):
            return real_connect(sock, address)
        raise NetworkBlocked(f"network access attempted: {address!r}")

    monkeypatch.setattr(socket.socket, "connect", guarded_connect)
    monkeypatch.setattr(socket, "getaddrinfo", guarded_getaddrinfo)
    monkeypatch.delenv("OPENAI_API_KEY", raising=False)


@pytest.fixture
def pg_url() -> str:
    url = os.environ.get(PG_ENV)
    if not url:
        pytest.skip(f"{PG_ENV} is not set")
    return url
