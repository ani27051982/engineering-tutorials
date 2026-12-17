"""Unit tests for the Proxy pattern (structural/proxy).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from structural.proxy import AccessControlProxy, CachingProxy, SlowDataService
from tests.helpers import FakeClock

pytestmark = pytest.mark.unit


def make_service() -> SlowDataService:
    return SlowDataService({"user:1": "Ann", "user:2": "Bob"})


def test_slow_service_sleeps_through_injected_sleeper() -> None:
    slept: list[int] = []
    service = SlowDataService({"k": "v"}, latency_ms=250, sleeper=slept.append)
    assert service.fetch("k") == "v"
    assert slept == [250]


def test_cache_hit_does_not_call_backend() -> None:
    service, clock = make_service(), FakeClock()
    proxy = CachingProxy(service, clock, ttl_ms=1000)
    assert [proxy.fetch("user:1") for _ in range(3)] == ["Ann"] * 3
    assert service.calls == 1
    assert (proxy.hits, proxy.misses) == (2, 1)


def test_cache_entry_expires_exactly_at_ttl() -> None:
    service, clock = make_service(), FakeClock()
    proxy = CachingProxy(service, clock, ttl_ms=1000)
    proxy.fetch("user:1")
    clock.now = 999
    proxy.fetch("user:1")
    assert service.calls == 1
    clock.now = 1000
    proxy.fetch("user:1")
    assert service.calls == 2


def test_keys_are_cached_independently() -> None:
    service = make_service()
    proxy = CachingProxy(service, FakeClock(), ttl_ms=1000)
    proxy.fetch("user:1")
    proxy.fetch("user:2")
    assert service.calls == 2


def test_errors_are_not_cached() -> None:
    service = make_service()
    proxy = CachingProxy(service, FakeClock(), ttl_ms=1000)
    for _ in range(2):
        with pytest.raises(KeyError):
            proxy.fetch("missing")
    assert service.calls == 2


def test_invalidate_forces_a_refetch() -> None:
    service = make_service()
    proxy = CachingProxy(service, FakeClock(), ttl_ms=1000)
    proxy.fetch("user:1")
    proxy.invalidate("user:1")
    proxy.fetch("user:1")
    assert service.calls == 2


def test_negative_ttl_is_rejected() -> None:
    with pytest.raises(ValueError):
        CachingProxy(make_service(), FakeClock(), ttl_ms=-1)


def test_access_control_allows_permitted_role() -> None:
    proxy = AccessControlProxy(make_service(), role="admin", allowed_roles={"admin"})
    assert proxy.fetch("user:2") == "Bob"


def test_access_control_blocks_before_reaching_backend() -> None:
    service = make_service()
    proxy = AccessControlProxy(service, role="guest", allowed_roles={"admin"})
    with pytest.raises(PermissionError):
        proxy.fetch("user:1")
    assert service.calls == 0


def test_proxies_stack() -> None:
    service = make_service()
    proxy = AccessControlProxy(
        CachingProxy(service, FakeClock(), ttl_ms=1000), role="admin", allowed_roles={"admin"}
    )
    proxy.fetch("user:1")
    proxy.fetch("user:1")
    assert service.calls == 1
