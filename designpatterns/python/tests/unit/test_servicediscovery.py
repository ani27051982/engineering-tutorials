"""Unit tests for the Service Discovery pattern (microservices/servicediscovery).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.servicediscovery import (
    DiscoveryClient,
    NoHealthyInstanceError,
    ServiceRegistry,
    UnknownInstanceError,
    UnknownServiceError,
)
from tests.helpers import FakeClock

pytestmark = pytest.mark.unit


@pytest.fixture
def clock() -> FakeClock:
    return FakeClock()


@pytest.fixture
def registry(clock: FakeClock) -> ServiceRegistry:
    return ServiceRegistry(ttl_ms=1000, clock=clock)


def test_registered_instances_are_listed_sorted_by_id(registry: ServiceRegistry) -> None:
    registry.register("orders", "o-2", "10.0.0.2:80")
    registry.register("orders", "o-1", "10.0.0.1:80")
    registry.register("users", "u-1", "10.0.1.1:80")
    instances = registry.healthy_instances("orders")
    assert [(i.instance_id, i.address) for i in instances] == [("o-1", "10.0.0.1:80"), ("o-2", "10.0.0.2:80")]
    assert instances[0].service == "orders"


def test_instance_expires_exactly_at_the_ttl(registry: ServiceRegistry, clock: FakeClock) -> None:
    registry.register("orders", "o-1", "a")
    clock.advance(999)
    assert len(registry.healthy_instances("orders")) == 1
    clock.advance(1)
    with pytest.raises(NoHealthyInstanceError):
        registry.healthy_instances("orders")


def test_heartbeat_extends_the_lease(registry: ServiceRegistry, clock: FakeClock) -> None:
    registry.register("orders", "o-1", "a")
    for _ in range(5):
        clock.advance(900)
        registry.heartbeat("orders", "o-1")
    assert registry.healthy_instances("orders")[0].last_heartbeat_ms == 4500


def test_heartbeat_for_unknown_or_expired_instance_fails(registry: ServiceRegistry, clock: FakeClock) -> None:
    with pytest.raises(UnknownInstanceError):
        registry.heartbeat("orders", "ghost")
    registry.register("orders", "o-1", "a")
    clock.advance(1000)
    with pytest.raises(UnknownInstanceError, match="expired"):
        registry.heartbeat("orders", "o-1")
    # The failed heartbeat removed it: the service is now unknown.
    with pytest.raises(UnknownServiceError):
        registry.healthy_instances("orders")


def test_re_registering_replaces_the_address_and_refreshes(registry: ServiceRegistry, clock: FakeClock) -> None:
    registry.register("orders", "o-1", "old")
    clock.advance(800)
    registry.register("orders", "o-1", "new")
    clock.advance(800)
    assert [i.address for i in registry.healthy_instances("orders")] == ["new"]


def test_deregister_is_idempotent(registry: ServiceRegistry) -> None:
    registry.register("orders", "o-1", "a")
    assert registry.deregister("orders", "o-1") is True
    assert registry.deregister("orders", "o-1") is False
    assert registry.deregister("nothing", "x") is False
    with pytest.raises(UnknownServiceError):
        registry.healthy_instances("orders")


def test_evict_expired_counts_removed_instances(registry: ServiceRegistry, clock: FakeClock) -> None:
    registry.register("orders", "o-1", "a")
    registry.register("users", "u-1", "b")
    clock.advance(500)
    registry.register("orders", "o-2", "c")
    clock.advance(500)
    assert registry.evict_expired() == 2
    assert registry.evict_expired() == 0
    assert [i.instance_id for i in registry.healthy_instances("orders")] == ["o-2"]


@pytest.mark.parametrize(("service", "instance_id", "address"), [("", "i", "a"), ("s", "", "a"), ("s", "i", "")])
def test_blank_fields_are_rejected(registry: ServiceRegistry, service: str, instance_id: str, address: str) -> None:
    with pytest.raises(ValueError):
        registry.register(service, instance_id, address)


def test_ttl_must_be_positive(clock: FakeClock) -> None:
    with pytest.raises(ValueError):
        ServiceRegistry(0, clock)


def test_client_round_robins_and_skips_expired_instances(registry: ServiceRegistry, clock: FakeClock) -> None:
    client = DiscoveryClient(registry)
    registry.register("orders", "o-1", "a")
    registry.register("orders", "o-2", "b")
    registry.register("orders", "o-3", "c")
    assert [client.next_instance("orders").address for _ in range(4)] == ["a", "b", "c", "a"]
    clock.advance(600)
    registry.heartbeat("orders", "o-1")
    registry.heartbeat("orders", "o-3")
    clock.advance(400)  # o-2 expires
    # counter is 4 and two instances are left: 4 % 2 == 0 -> "a"
    assert [client.next_instance("orders").address for _ in range(3)] == ["a", "c", "a"]


def test_client_errors_do_not_advance_the_counter(registry: ServiceRegistry) -> None:
    client = DiscoveryClient(registry)
    with pytest.raises(UnknownServiceError):
        client.next_instance("orders")
    registry.register("orders", "o-1", "a")
    registry.register("orders", "o-2", "b")
    assert client.next_instance("orders").address == "a"
