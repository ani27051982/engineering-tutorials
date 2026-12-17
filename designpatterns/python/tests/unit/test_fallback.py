"""Unit tests for the Fallback pattern (microservices/fallback).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.fallback import FallbackChain, FallbackResult, FallbackSource, NoFallbackLeftError

pytestmark = pytest.mark.unit


class Engine:
    """A recommendation engine that can be switched off."""

    def __init__(self) -> None:
        self.healthy = True
        self.version = 0

    def __call__(self, user: str) -> str:
        if not self.healthy:
            raise ConnectionError("engine down")
        self.version += 1
        return f"recs-{user}-v{self.version}"


def test_primary_success_is_returned_and_cached() -> None:
    chain = FallbackChain(Engine(), lambda: "bestsellers")
    assert chain.get("u1") == FallbackResult("recs-u1-v1", FallbackSource.PRIMARY)
    assert chain.cached("u1") == "recs-u1-v1"


def test_failure_serves_last_known_good_then_refreshes() -> None:
    engine = Engine()
    chain = FallbackChain(engine, lambda: "bestsellers")
    chain.get("u1")
    engine.healthy = False
    assert chain.get("u1") == FallbackResult("recs-u1-v1", FallbackSource.CACHE)
    engine.healthy = True
    chain.get("u1")
    engine.healthy = False
    assert chain.get("u1").value == "recs-u1-v2"


def test_cache_miss_uses_the_default_which_is_not_cached() -> None:
    engine = Engine()
    engine.healthy = False
    chain = FallbackChain(engine, lambda: "bestsellers")
    assert chain.get("u9") == FallbackResult("bestsellers", FallbackSource.DEFAULT)
    assert chain.cached("u9") is None


def test_failing_default_moves_on_to_an_error_listing_every_step() -> None:
    engine = Engine()
    engine.healthy = False

    def broken_default() -> str:
        raise RuntimeError("defaults file missing")

    with pytest.raises(NoFallbackLeftError) as info:
        FallbackChain(engine, broken_default).get("u1")
    assert info.value.failures == {
        FallbackSource.PRIMARY: "engine down",
        FallbackSource.CACHE: "no cached value",
        FallbackSource.DEFAULT: "defaults file missing",
    }
    assert info.value.http_status == 503


def test_without_default_a_miss_is_an_error() -> None:
    engine = Engine()
    engine.healthy = False
    with pytest.raises(NoFallbackLeftError) as info:
        FallbackChain(engine).get("u1")
    assert info.value.key == "u1"
    assert info.value.failures[FallbackSource.DEFAULT] == "no default configured"
