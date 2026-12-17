"""Integration: transactional outbox -> work queue with DLQ -> idempotent consumer.

The outbox relay publishes ``order.placed`` events to a work queue. A relay
crash between "published" and "marked sent" publishes an event twice; the
idempotent consumer charges it once. An order from a blocked customer cannot
be billed: it is retried, then parked in the dead letter queue while the other
orders keep flowing.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.deadletterqueue import DeadLetterQueue, Outcome, RetryingConsumer, WorkQueue
from microservices.idempotentconsumer import ConsumerTransaction, IdempotentMessageConsumer, Message
from microservices.outbox import InMemoryStore, OrderService, OutboxEvent, OutboxRelay
from tests.helpers import FakeClock

pytestmark = pytest.mark.integration

BLOCKED = {"mallory"}


def charge(message: Message, tx: ConsumerTransaction) -> None:
    customer, amount = message.body.split(":")
    if customer in BLOCKED:
        raise PermissionError(f"customer {customer} is blocked")
    tx.put(customer, tx.get(customer) + int(amount))


def test_outbox_duplicates_are_charged_once_and_poison_goes_to_the_dlq(monkeypatch: pytest.MonkeyPatch) -> None:
    store = InMemoryStore()
    orders = OrderService(store)
    orders.place_order("o1", "ann", 500)
    orders.place_order("o2", "mallory", 900)
    orders.place_order("o3", "ann", 250)

    queue, dlq = WorkQueue(), DeadLetterQueue()
    billing = IdempotentMessageConsumer(charge, FakeClock(), 60_000)
    consumer = RetryingConsumer(queue, dlq, lambda m: billing.handle(Message(m.message_id, m.body)), max_attempts=3)

    def publish(event: OutboxEvent) -> None:
        queue.publish(event.event_id, f"{event.payload['customer']}:{event.payload['amount_cents']}")

    # The relay crashes once right after publishing evt-1, before marking it sent.
    real_mark_sent = store.mark_sent
    crashed = {"done": False}

    def mark_sent_crashing_once(event_id: str) -> None:
        if not crashed["done"]:
            crashed["done"] = True
            raise RuntimeError("relay crashed")
        real_mark_sent(event_id)

    monkeypatch.setattr(store, "mark_sent", mark_sent_crashing_once)
    relay = OutboxRelay(store, publish)
    with pytest.raises(RuntimeError):
        relay.run_once()
    assert relay.run_once() == 3  # evt-1 is published a second time
    assert queue.depth() == 4

    deliveries = consumer.drain()
    assert billing.value("ann") == 750
    assert billing.duplicates() == 1
    assert [d.message_id for d in deliveries if d.outcome is Outcome.ACKED] == ["evt-1", "evt-1", "evt-3"]
    [dead] = dlq.entries()
    assert (dead.message_id, dead.attempts, dead.reason) == ("evt-2", 3, "customer mallory is blocked")
    assert store.pending_events() == []
