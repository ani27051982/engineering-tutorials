"""Regression: every case in fixtures/regression/servicediscovery.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from microservices.servicediscovery import DiscoveryClient, ServiceRegistry
from tests.fixture_loader import load_fixture
from tests.helpers import FakeClock

pytestmark = pytest.mark.regression

CASES = load_fixture("servicediscovery")["cases"]


def run(ttl_ms: int, ops: list[list[Any]]) -> list[Any]:
    clock = FakeClock()
    registry = ServiceRegistry(ttl_ms, clock)
    client = DiscoveryClient(registry)
    out: list[Any] = []
    for op, *args in ops:
        try:
            if op == "advance":
                clock.advance(args[0])
                out.append(None)
            elif op == "healthy_instances":
                out.append([i.instance_id for i in registry.healthy_instances(*args)])
            elif op == "next_instance":
                out.append(client.next_instance(*args).address)
            else:  # register, heartbeat, deregister, evict_expired
                out.append(getattr(registry, op)(*args))
        except (LookupError, ValueError):
            out.append("error")
    return out


@pytest.mark.parametrize("case", CASES, ids=[c["name"] for c in CASES])
def test_service_discovery_case(case: dict[str, Any]) -> None:
    assert run(case["ttl_ms"], case["ops"]) == case["expected"]
