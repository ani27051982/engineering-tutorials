"""Integration: outbox relay -> observer EventBus -> idempotent consumer.

The consumer must see each event exactly once even though the relay may
publish an event more than once (at-least-once delivery).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.observer import CallbackSubscriber, EventBus
from microservices.outbox import IdempotentConsumer, InMemoryStore, OrderService, OutboxEvent, OutboxRelay

pytestmark = pytest.mark.integration


def wire() -> tuple[InMemoryStore, OrderService, EventBus, IdempotentConsumer, list[str]]:
    store = InMemoryStore()
    bus = EventBus()
    processed: list[str] = []
    consumer = IdempotentConsumer(lambda e: processed.append(e.payload["order_id"]))
    bus.subscribe(CallbackSubscriber("billing", lambda _topic, event: consumer.handle(event)), "order.placed")
    return store, OrderService(store), bus, consumer, processed


def test_each_event_reaches_the_consumer_once_when_relay_runs_twice() -> None:
    store, service, bus, _consumer, processed = wire()
    service.place_order("o1", "ann", 100)
    service.place_order("o2", "bob", 200)
    relay = OutboxRelay(store, lambda e: bus.publish(e.topic, e))
    assert relay.run_once() == 2
    assert relay.run_once() == 0
    assert processed == ["o1", "o2"]


def test_failed_publish_is_retried_on_next_run_in_order() -> None:
    store, service, bus, _consumer, processed = wire()
    service.place_order("o1", "ann", 100)
    service.place_order("o2", "bob", 200)
    failures = {"left": 1}

    def flaky_publish(event: OutboxEvent) -> None:
        if failures["left"]:
            failures["left"] -= 1
            raise ConnectionError("broker unavailable")
        bus.publish(event.topic, event)

    relay = OutboxRelay(store, flaky_publish)
    assert relay.run_once() == 0
    assert processed == []
    assert relay.run_once() == 2
    assert processed == ["o1", "o2"]


def test_crash_after_publish_before_mark_sent_is_deduplicated(monkeypatch: pytest.MonkeyPatch) -> None:
    store, service, bus, consumer, processed = wire()
    service.place_order("o1", "ann", 100)

    real_mark_sent = store.mark_sent
    crashed = {"done": False}

    def mark_sent_crashing_once(event_id: str) -> None:
        if not crashed["done"]:
            crashed["done"] = True
            raise RuntimeError("relay crashed before recording the send")
        real_mark_sent(event_id)

    monkeypatch.setattr(store, "mark_sent", mark_sent_crashing_once)
    relay = OutboxRelay(store, lambda e: bus.publish(e.topic, e))
    with pytest.raises(RuntimeError):
        relay.run_once()  # published, but not marked sent
    assert relay.run_once() == 1  # published again
    assert processed == ["o1"]
    assert consumer.duplicates == 1
