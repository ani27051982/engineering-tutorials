"""Shared fixtures and suite hygiene for the provider-SDK lessons.

Author: Animesh Kumar Dubey

* Every test carries exactly one suite marker that matches its folder.
* Every test runs with the network switched off at the socket layer: a request that
  escapes the respx router fails with ``NetworkBlocked`` instead of reaching a
  provider. This is the safety net behind "never a real network call".
* SDK retry sleeps are recorded instead of slept, and jitter is pinned, so retry
  tests are instant and exact.
"""

from __future__ import annotations

import socket
from pathlib import Path

import pytest
import respx

from fakes import offline_anthropic, offline_openai

SUITES = ("unit", "integration", "regression")
TESTS_DIR = Path(__file__).resolve().parent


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
    # Keys and URLs from a developer shell must not change what the tests do.
    for var in ("ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN", "ANTHROPIC_BASE_URL", "OPENAI_API_KEY", "OPENAI_BASE_URL"):
        monkeypatch.delenv(var, raising=False)


@pytest.fixture
def router() -> respx.Router:
    """A respx router that fails the test on any request it has no route for."""
    return respx.Router(assert_all_mocked=True, assert_all_called=False)


@pytest.fixture
def anthropic_client(router: respx.Router):
    return offline_anthropic(router)


@pytest.fixture
def openai_client(router: respx.Router):
    return offline_openai(router)


@pytest.fixture
def sleeps(monkeypatch: pytest.MonkeyPatch) -> list[float]:
    """Record SDK retry sleeps instead of sleeping, with jitter pinned to zero.

    Both SDKs call ``time.sleep`` from ``_base_client`` and draw jitter from the
    module-level ``random`` imported there."""
    import anthropic._base_client
    import openai._base_client

    recorded: list[float] = []
    monkeypatch.setattr(anthropic._base_client.time, "sleep", recorded.append)
    monkeypatch.setattr(anthropic._base_client, "random", lambda: 0.0)
    monkeypatch.setattr(openai._base_client, "random", lambda: 0.0)
    return recorded
