"""Transactional Outbox: never lose an event, never publish a phantom one.

The problem: a service must save an order *and* tell others about it. Writing
to the database and then publishing to a broker is two systems; a crash in
between either loses the event or announces an order that was never saved.

The pattern:

1. Save the order and append its event to an *outbox table* in the **same
   local transaction** (``InMemoryStore.transaction``). Both commit or neither.
2. A separate ``OutboxRelay`` reads pending events in order, publishes them
   and marks them sent. If publishing fails the event stays pending and the
   next run tries again.
3. Because a crash between "publish" and "mark sent" causes a re-publish,
   delivery is *at least once*. Consumers make that safe by de-duplicating on
   the event id (``IdempotentConsumer``).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import copy
import itertools
from collections.abc import Callable, Iterator
from contextlib import contextmanager
from dataclasses import dataclass, field
from typing import Any


class DuplicateKeyError(Exception):
    """A write violated a unique key (order id or event id)."""


@dataclass(frozen=True)
class Order:
    """A saved order."""

    order_id: str
    customer: str
    amount_cents: int


@dataclass(frozen=True)
class OutboxEvent:
    """An event waiting in (or already sent from) the outbox."""

    event_id: str
    topic: str
    payload: dict[str, Any] = field(default_factory=dict)


@dataclass
class _Tables:
    """Everything the store persists. Copied wholesale to implement rollback."""

    orders: dict[str, Order] = field(default_factory=dict)
    outbox: list[OutboxEvent] = field(default_factory=list)
    sent: set[str] = field(default_factory=set)


class Transaction:
    """Writes staged inside :meth:`InMemoryStore.transaction`."""

    def __init__(self, tables: _Tables) -> None:
        """Operate on a private working copy of the tables."""
        self._tables = tables

    def save_order(self, order: Order) -> None:
        """Insert ``order``.

        Raises:
            DuplicateKeyError: if the order id already exists.
        """
        if order.order_id in self._tables.orders:
            raise DuplicateKeyError(f"order {order.order_id} already exists")
        self._tables.orders[order.order_id] = order

    def append_event(self, event: OutboxEvent) -> None:
        """Append ``event`` to the outbox.

        Raises:
            DuplicateKeyError: if the event id already exists.
        """
        if any(e.event_id == event.event_id for e in self._tables.outbox):
            raise DuplicateKeyError(f"event {event.event_id} already exists")
        self._tables.outbox.append(event)


class InMemoryStore:
    """A tiny "database" with all-or-nothing transactions.

    A transaction works on a deep copy of the tables; on success the copy
    replaces the real tables in one assignment (the commit), on any exception
    the copy is thrown away (the rollback).
    """

    def __init__(self) -> None:
        """Create an empty store."""
        self._tables = _Tables()

    @contextmanager
    def transaction(self) -> Iterator[Transaction]:
        """Open a transaction: commit on normal exit, roll back on exception."""
        working = copy.deepcopy(self._tables)
        yield Transaction(working)
        # Only reached when the with-block did not raise: commit.
        self._tables = working

    def get_order(self, order_id: str) -> Order | None:
        """Return the committed order or ``None``."""
        return self._tables.orders.get(order_id)

    def order_count(self) -> int:
        """Number of committed orders."""
        return len(self._tables.orders)

    def all_events(self) -> list[OutboxEvent]:
        """Every committed outbox event, in insertion order."""
        return list(self._tables.outbox)

    def pending_events(self) -> list[OutboxEvent]:
        """Committed events not yet marked sent, in insertion order."""
        return [e for e in self._tables.outbox if e.event_id not in self._tables.sent]

    def mark_sent(self, event_id: str) -> None:
        """Record that ``event_id`` was published."""
        self._tables.sent.add(event_id)


def _counter_ids(prefix: str) -> Callable[[], str]:
    """Return a generator of ``<prefix>-1``, ``<prefix>-2``, ... (deterministic ids)."""
    counter = itertools.count(1)

    def next_id() -> str:
        return f"{prefix}-{next(counter)}"

    return next_id


class OrderService:
    """Business code that uses the outbox: one transaction, two writes."""

    def __init__(self, store: InMemoryStore, event_ids: Callable[[], str] | None = None) -> None:
        """Create a service; ``event_ids`` defaults to ``evt-1``, ``evt-2``, ..."""
        self._store = store
        self._event_ids = event_ids or _counter_ids("evt")

    def place_order(self, order_id: str, customer: str, amount_cents: int) -> OutboxEvent:
        """Save the order and its ``order.placed`` event atomically; return the event.

        Raises:
            ValueError: if the amount is not positive (nothing is written).
            DuplicateKeyError: if the order exists (nothing is written).
        """
        if amount_cents <= 0:
            raise ValueError("amount must be positive")
        event = OutboxEvent(
            self._event_ids(),
            "order.placed",
            {"order_id": order_id, "customer": customer, "amount_cents": amount_cents},
        )
        with self._store.transaction() as tx:
            tx.save_order(Order(order_id, customer, amount_cents))
            tx.append_event(event)
        return event


class OutboxRelay:
    """Moves pending events from the store to a publisher."""

    def __init__(self, store: InMemoryStore, publish: Callable[[OutboxEvent], object]) -> None:
        """Relay from ``store`` using ``publish`` (raises on failure; its return value is ignored)."""
        self._store = store
        self._publish = publish

    def run_once(self) -> int:
        """Publish pending events in order; return how many were published.

        Stops at the first publish failure instead of skipping ahead: skipping
        would deliver later events before earlier ones (e.g. "order.cancelled"
        before "order.placed"). The failed event stays pending for the next run.
        """
        published = 0
        for event in self._store.pending_events():
            try:
                self._publish(event)
            except Exception:  # noqa: BLE001 - leave it pending and retry later
                break
            self._store.mark_sent(event.event_id)
            published += 1
        return published


class IdempotentConsumer:
    """Wraps a handler so each event id is processed at most once."""

    def __init__(self, handler: Callable[[OutboxEvent], object]) -> None:
        """Call ``handler`` for every event id seen for the first time."""
        self._handler = handler
        self._seen: set[str] = set()
        #: Number of duplicates that were ignored.
        self.duplicates = 0

    def handle(self, event: OutboxEvent) -> bool:
        """Process ``event`` unless already seen. Returns whether it was processed.

        The id is recorded only after the handler succeeds, so an event whose
        handling failed is processed again when it is redelivered.
        """
        if event.event_id in self._seen:
            self.duplicates += 1
            return False
        self._handler(event)
        self._seen.add(event.event_id)
        return True


def main() -> None:
    """Demo: order and event saved in one transaction, a relay that survives a broker outage, an idempotent consumer.

    Run from ``designpatterns/python``::

        python3 -m microservices.outbox.outbox
    """
    print("== Transactional Outbox ==")
    store = InMemoryStore()
    orders = OrderService(store)
    first = orders.place_order("o-1", "ana", 2_500)
    orders.place_order("o-2", "ben", 990)
    pending = [e.event_id for e in store.pending_events()]
    print(f"place o-1, o-2 -> orders {store.order_count()}, pending events {pending}")
    print(f"  first event -> {first.topic} {first.payload}")
    # A duplicate order rolls back BOTH writes: no order and no phantom event.
    try:
        orders.place_order("o-1", "ana", 100)
    except DuplicateKeyError as exc:
        print(f"place o-1 again -> error: {exc}; orders {store.order_count()}, events {len(store.all_events())}")

    received: list[str] = []
    consumer = IdempotentConsumer(lambda e: received.append(e.payload["order_id"]))
    broker_up = [False]

    def publish(event: OutboxEvent) -> None:
        if not broker_up[0]:
            raise ConnectionError("broker unavailable")
        consumer.handle(event)

    relay = OutboxRelay(store, publish)
    print(f"relay.run_once() with the broker down -> published {relay.run_once()}, "
          f"still pending {len(store.pending_events())}")
    broker_up[0] = True
    print(f"relay.run_once() with the broker up -> published {relay.run_once()}, consumer got {received}")
    print(f"relay.run_once() again -> published {relay.run_once()} (nothing pending)")
    # The relay may crash after publishing but before mark_sent, so a redelivery is possible.
    print(f"redeliver {first.event_id} to the consumer -> processed {consumer.handle(first)}, "
          f"duplicates {consumer.duplicates}")
    try:
        orders.place_order("o-3", "cy", 0)
    except ValueError as exc:
        print(f"place_order with amount 0 -> error: {exc}")


if __name__ == "__main__":
    main()
