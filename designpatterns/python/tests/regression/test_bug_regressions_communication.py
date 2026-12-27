"""Named regressions for the communication patterns (service discovery, API
composition, backend for frontend, pub/sub). Each test name states the bug.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.apicomposition import ApiComposer
from microservices.backendforfrontend import CatalogService, MobileBff, Product, WebBff
from microservices.pubsub import PubSubBroker
from microservices.servicediscovery import DiscoveryClient, ServiceRegistry, UnknownInstanceError
from tests.helpers import FakeClock

pytestmark = pytest.mark.regression


def test_round_robin_index_stays_in_range_after_an_instance_expires() -> None:
    """Bug: keeping a raw index into the old list raised IndexError once the list shrank."""
    clock = FakeClock()
    registry = ServiceRegistry(1000, clock)
    client = DiscoveryClient(registry)
    for i in range(3):
        registry.register("orders", f"o-{i}", f"addr-{i}")
    client.next_instance("orders")
    client.next_instance("orders")  # counter now points at the third instance
    clock.advance(500)
    registry.heartbeat("orders", "o-0")
    clock.advance(500)  # o-1 and o-2 expire
    assert client.next_instance("orders").address == "addr-0"


def test_heartbeat_does_not_revive_an_expired_instance() -> None:
    """Bug: heartbeat refreshed the timestamp of an instance callers had already stopped using."""
    clock = FakeClock()
    registry = ServiceRegistry(100, clock)
    registry.register("users", "u-1", "a")
    clock.advance(100)
    with pytest.raises(UnknownInstanceError):
        registry.heartbeat("users", "u-1")


def test_composer_calls_later_parts_after_an_earlier_part_fails() -> None:
    """Bug: returning at the first exception skipped the remaining downstream calls,
    which a real parallel fan-out would already have made."""
    called: list[str] = []

    def boom() -> int:
        called.append("a")
        raise RuntimeError("a down")

    composer = ApiComposer().add_part("a", False, boom).add_part("b", True, lambda: called.append("b") or 2)
    assert composer.compose().values == {"b": 2}
    assert called == ["a", "b"]


def test_mobile_next_page_is_none_when_the_last_page_is_exactly_full() -> None:
    """Bug: ``len(items) == page_size`` was used as "there is more", so a full last page
    pointed to an empty one."""
    catalog = CatalogService([Product(f"p{i}", "n", "d", 1, "u", "c", 1, 1) for i in range(4)])
    assert MobileBff(catalog, page_size=2).product_list(2).next_page is None


def test_ack_in_one_subscription_does_not_remove_the_other_copy() -> None:
    """Bug: subscriptions shared one queue entry, so the first ack deleted everyone's copy."""
    broker = PubSubBroker(1000, FakeClock())
    broker.subscribe("a", "t")
    broker.subscribe("b", "t")
    broker.publish("t", "x")
    broker.poll("a", 1)
    broker.ack("a", "m1")
    assert [m.attempt for m in broker.poll("b", 1)] == [1]


def test_wildcard_does_not_match_extra_segments() -> None:
    """Bug: a prefix test (``topic.startswith("orders.")``) let ``orders.*`` match ``orders.created.eu``."""
    broker = PubSubBroker(1000, FakeClock())
    broker.subscribe("s", "orders.*")
    broker.publish("orders.created.eu", "x")
    assert broker.poll("s", 10) == []


def test_negative_related_limit_is_rejected() -> None:
    """Bug: ``related[:-1]`` silently dropped the last related product instead of failing."""
    with pytest.raises(ValueError):
        WebBff(CatalogService([]), related_limit=-1)
