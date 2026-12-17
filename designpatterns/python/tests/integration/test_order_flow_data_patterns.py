"""Integration: database per service -> event store -> queue with DLQ -> idempotent consumer -> CQRS view.

The order service checks credit through the customer service's API and records
each accepted order as an ``OrderPlaced`` event in an event-sourced store. A
relay publishes the store's events to a work queue (at least once, so one event
arrives twice). A retrying consumer with a dead letter queue hands each message
to an idempotent billing consumer, whose handler also removes the item from the
catalogue's write model. The catalogue's CQRS read model shows the stock change
only after projection. An order for an unknown product is a poison message: it
ends in the DLQ and is redriven once the product exists.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass

import pytest

from microservices.cqrs import CatalogProjector, CatalogWriteModel, ProductListView
from microservices.databaseperservice import CreditLimitExceededError, CustomerService, OrderService
from microservices.deadletterqueue import DeadLetterQueue, Outcome, RetryingConsumer, WorkQueue
from microservices.eventsourcing import ConcurrencyConflictError, EventStore
from microservices.idempotentconsumer import ConsumerTransaction, IdempotentMessageConsumer, Message
from tests.helpers import FakeClock

pytestmark = pytest.mark.integration


@dataclass(frozen=True)
class OrderPlaced:
    """The order service's event, stored in the event store."""

    order_id: str
    customer_id: str
    amount_cents: int
    sku: str


class Shop:
    """All the services of the flow, wired together in memory."""

    def __init__(self) -> None:
        self.customers = CustomerService()
        self.customers.register_customer("c1", 10000)
        self.customers.register_customer("c2", 3000)
        self.orders = OrderService(self.customers)
        self.events = EventStore()

        self.catalog = CatalogWriteModel()
        self.view = ProductListView()
        self.projector = CatalogProjector(self.catalog, self.view)
        self.catalog.create_product("sku-1", "Mug", "kitchen", 1200)
        self.catalog.adjust_stock("sku-1", 2)
        self.catalog.create_product("sku-2", "Lamp", "living", 4000)
        self.catalog.adjust_stock("sku-2", 1)
        self.projector.project()

        self.billing = IdempotentMessageConsumer(self.bill_and_pick, FakeClock(), 60_000)
        self.queue, self.dlq = WorkQueue(), DeadLetterQueue()
        self.consumer = RetryingConsumer(
            self.queue, self.dlq, lambda m: self.billing.handle(Message(m.message_id, m.body)), max_attempts=2)
        self.relayed = 0

    def place(self, order_id: str, customer_id: str, amount_cents: int, sku: str) -> None:
        self.orders.place_order(order_id, customer_id, amount_cents)
        self.events.append(f"order-{order_id}", 0, [OrderPlaced(order_id, customer_id, amount_cents, sku)])

    def relay(self, duplicate_first: bool = False) -> None:
        for i, recorded in enumerate(self.events.read_all(self.relayed)):
            event = recorded.event
            assert isinstance(event, OrderPlaced)
            body = f"{event.customer_id}:{event.amount_cents}:{event.sku}"
            message_id = f"{recorded.stream_id}@{recorded.version}"
            self.queue.publish(message_id, body)
            if duplicate_first and i == 0:
                self.queue.publish(message_id, body)  # the broker redelivers: at least once
            self.relayed = recorded.position

    def bill_and_pick(self, message: Message, tx: ConsumerTransaction) -> None:
        customer, amount, sku = message.body.split(":")
        tx.put(customer, tx.get(customer) + int(amount))
        # Last write of the handler: if the product is unknown this raises and
        # the billing write above is rolled back with it.
        self.catalog.adjust_stock(sku, -1)


def test_orders_flow_through_every_pattern() -> None:
    shop = Shop()
    shop.place("o1", "c1", 1200, "sku-1")
    with pytest.raises(CreditLimitExceededError):
        shop.place("o2", "c2", 4000, "sku-2")  # refused by the customer service: no event
    shop.place("o3", "c1", 4000, "sku-2")
    shop.place("o4", "c1", 1200, "sku-404")  # credit is fine, but the product does not exist
    assert shop.events.version("order-o2") == 0
    assert shop.customers.available_credit("c1") == 3600

    # A retried request cannot record the same order twice: the stream moved on.
    with pytest.raises(ConcurrencyConflictError):
        shop.events.append("order-o1", 0, [OrderPlaced("o1", "c1", 1200, "sku-1")])

    shop.relay(duplicate_first=True)
    deliveries = [(d.message_id, d.outcome, d.attempt) for d in shop.consumer.drain()]
    assert deliveries == [
        ("order-o1@1", Outcome.ACKED, 1),
        ("order-o1@1", Outcome.ACKED, 1),  # the duplicate: acknowledged, but skipped by billing
        ("order-o3@1", Outcome.ACKED, 1),
        ("order-o4@1", Outcome.RETRIED, 1),
        ("order-o4@1", Outcome.DEAD_LETTERED, 2),
    ]
    assert shop.billing.value("c1") == 5200
    assert shop.billing.duplicates() == 1
    [dead] = shop.dlq.entries()
    assert (dead.message_id, dead.attempts) == ("order-o4@1", 2)
    assert "sku-404" in dead.reason

    # The read model is eventually consistent: still the old stock...
    assert [r.in_stock for r in shop.view.list_category("living")] == [True]
    assert shop.projector.lag() == 2
    shop.projector.project()
    # ...until the projection runs.
    assert [r.in_stock for r in shop.view.list_category("living")] == [False]
    assert [r.in_stock for r in shop.view.list_category("kitchen")] == [True]

    # Fix the cause (the product now exists), then redrive the dead letter.
    shop.catalog.create_product("sku-404", "Kettle", "kitchen", 1200)
    shop.catalog.adjust_stock("sku-404", 5)
    assert shop.dlq.redrive(shop.queue) == 1
    assert [d.outcome for d in shop.consumer.drain()] == [Outcome.ACKED]
    assert shop.billing.value("c1") == 6400
    shop.projector.project()
    assert [r.sku for r in shop.view.list_category("kitchen")] == ["sku-1", "sku-404"]


def test_relaying_twice_publishes_nothing_new() -> None:
    shop = Shop()
    shop.place("o1", "c1", 1200, "sku-1")
    shop.relay()
    shop.relay()
    assert shop.queue.depth() == 1
