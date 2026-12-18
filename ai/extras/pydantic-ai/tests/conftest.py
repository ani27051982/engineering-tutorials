"""Shared fixtures and suite hygiene for the pydantic-ai lessons.

Author: Animesh Kumar Dubey

* Every test carries exactly one suite marker that matches its folder.
* ``offline`` is imported first, so the banner and the version check (an HTTP call)
  are off before ``pydantic_ai`` is imported anywhere.
* ``models.ALLOW_MODEL_REQUESTS = False``: a real model (``anthropic:...``) refuses
  to send a request. TestModel and FunctionModel are exempt by design.
* Sockets are blocked as a second net: anything that still tries the network fails
  with ``NetworkBlocked``.
"""

from __future__ import annotations

import offline  # noqa: F401  (first import on purpose)

import socket
from pathlib import Path

import pytest
from pydantic_ai import models

SUITES = ("unit", "integration", "regression")
TESTS_DIR = Path(__file__).resolve().parent

models.ALLOW_MODEL_REQUESTS = False


class NetworkBlocked(RuntimeError):
    """A test tried to open a real network connection."""


def pytest_collection_modifyitems(config: pytest.Config, items: list[pytest.Item]) -> None:
    problems = []
    for item in items:
        marks = [m.name for m in item.iter_markers() if m.name in SUITES]
        suite = Path(str(item.fspath)).resolve().relative_to(TESTS_DIR).parts[0]
        if len(marks) != 1 or marks[0] != suite:
            problems.append(f"{item.nodeid}: markers {marks}, suite folder {suite!r}")
    if problems:
        raise pytest.UsageError("bad suite markers:\n" + "\n".join(problems))


@pytest.fixture(autouse=True)
def no_network(monkeypatch: pytest.MonkeyPatch) -> None:
    def refuse(*args: object, **kwargs: object) -> None:
        raise NetworkBlocked(f"network access attempted: {args!r}")

    monkeypatch.setattr(socket.socket, "connect", refuse)
    monkeypatch.setattr(socket, "getaddrinfo", refuse)
    for var in ("ANTHROPIC_API_KEY", "OPENAI_API_KEY", "GEMINI_API_KEY", "GROQ_API_KEY"):
        monkeypatch.delenv(var, raising=False)
