"""Unit tests for the Transactional Outbox pattern (microservices/outbox).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.outbox import (
    DuplicateKeyError,
    IdempotentConsumer,
    InMemoryStore,
    Order,
    OrderService,
    OutboxEvent,
    OutboxRelay,
)

pytestmark = pytest.mark.unit


def test_place_order_writes_order_and_event_together() -> None:
    store = InMemoryStore()
    event = OrderService(store).place_order("o1", "ann", 500)
    assert store.get_order("o1") == Order("o1", "ann", 500)
    assert store.pending_events() == [event]
    assert event.payload == {"order_id": "o1", "customer": "ann", "amount_cents": 500}


def test_exception_inside_transaction_rolls_back_both_writes() -> None:
    store = InMemoryStore()
    with pytest.raises(RuntimeError):
        with store.transaction() as tx:
            tx.save_order(Order("o1", "ann", 500))
            tx.append_event(OutboxEvent("e1", "order.placed"))
            raise RuntimeError("disk full")
    assert store.order_count() == 0
    assert store.all_events() == []


def test_failing_event_write_rolls_back_the_order() -> None:
    store = InMemoryStore()
    service = OrderService(store, event_ids=lambda: "same-id")
    service.place_order("o1", "ann", 500)
    # The second order's event id collides, so the event write fails...
    with pytest.raises(DuplicateKeyError):
        service.place_order("o2", "bob", 700)
    # ...and the order written just before it in the same transaction is gone too.
    assert store.get_order("o2") is None
    assert len(store.all_events()) == 1


def test_duplicate_order_writes_nothing() -> None:
    store = InMemoryStore()
    service = OrderService(store)
    service.place_order("o1", "ann", 500)
    with pytest.raises(DuplicateKeyError):
        service.place_order("o1", "ann", 500)
    assert len(store.all_events()) == 1


def test_invalid_amount_is_rejected() -> None:
    with pytest.raises(ValueError):
        OrderService(InMemoryStore()).place_order("o1", "ann", 0)


def test_relay_publishes_in_order_and_marks_sent() -> None:
    store = InMemoryStore()
    service = OrderService(store)
    for i in range(3):
        service.place_order(f"o{i}", "ann", 100)
    published: list[str] = []
    relay = OutboxRelay(store, lambda e: published.append(e.event_id))
    assert relay.run_once() == 3
    assert published == ["evt-1", "evt-2", "evt-3"]
    assert store.pending_events() == []
    assert relay.run_once() == 0  # nothing left


def test_publish_failure_leaves_event_pending() -> None:
    store = InMemoryStore()
    service = OrderService(store)
    service.place_order("o1", "ann", 100)
    service.place_order("o2", "bob", 100)

    def broker_down(_event: OutboxEvent) -> None:
        raise ConnectionError("broker down")

    assert OutboxRelay(store, broker_down).run_once() == 0
    assert [e.event_id for e in store.pending_events()] == ["evt-1", "evt-2"]


def test_idempotent_consumer_processes_each_id_once() -> None:
    handled: list[str] = []
    consumer = IdempotentConsumer(lambda e: handled.append(e.event_id))
    event = OutboxEvent("e1", "t")
    assert consumer.handle(event) is True
    assert consumer.handle(event) is False
    assert handled == ["e1"]
    assert consumer.duplicates == 1


def test_consumer_retries_event_whose_handler_failed() -> None:
    attempts: list[str] = []

    def handler(event: OutboxEvent) -> None:
        attempts.append(event.event_id)
        if len(attempts) == 1:
            raise RuntimeError("transient")

    consumer = IdempotentConsumer(handler)
    with pytest.raises(RuntimeError):
        consumer.handle(OutboxEvent("e1", "t"))
    assert consumer.handle(OutboxEvent("e1", "t")) is True
    assert attempts == ["e1", "e1"]
