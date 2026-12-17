"""Named regressions for the microservices data patterns.

Each test name states the bug it guards against. If one fails, read its
docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.cqrs import CatalogProjector, CatalogWriteModel, CommandRejectedError, ProductListView
from microservices.databaseperservice import (
    CreditLimitExceededError,
    CustomerService,
    OrderService,
    SharedCustomerRow,
    SharedDatabase,
    SharedDatabaseOrderService,
)
from microservices.deadletterqueue import DeadLetterQueue, Outcome, QueueMessage, RetryingConsumer, WorkQueue
from microservices.eventsourcing import (
    AccountService,
    ConcurrencyConflictError,
    EventStore,
    MoneyDeposited,
    MoneyWithdrawn,
)
from microservices.idempotentconsumer import (
    ConsumerTransaction,
    Handler,
    IdempotentMessageConsumer,
    Message,
    RecordFirstConsumer,
)
from tests.helpers import FakeClock

pytestmark = pytest.mark.regression


# -- databaseperservice ------------------------------------------------------
def test_shared_table_credit_check_ignores_existing_reservations() -> None:
    """Bug: an order service reading the customer table re-implements the credit rule wrongly.

    With a shared database both 60.00 orders pass "amount <= limit" and the
    customer ends up over-committed; through the customer service's API the
    second order is refused.
    """
    db = SharedDatabase()
    db.customers["c1"] = SharedCustomerRow(credit_limit_cents=10000)
    shared = SharedDatabaseOrderService(db)
    shared.place_order("o1", "c1", 6000)
    shared.place_order("o2", "c1", 6000)
    assert db.over_committed("c1")

    customers = CustomerService()
    customers.register_customer("c1", 10000)
    orders = OrderService(customers)
    orders.place_order("o1", "c1", 6000)
    with pytest.raises(CreditLimitExceededError):
        orders.place_order("o2", "c1", 6000)
    assert customers.available_credit("c1") == 4000


def test_rejected_credit_reservation_must_not_leave_an_order_behind() -> None:
    """Bug: storing the order before asking for credit leaves a PLACED order without credit."""
    customers = CustomerService()
    customers.register_customer("c1", 100)
    orders = OrderService(customers)
    with pytest.raises(CreditLimitExceededError):
        orders.place_order("o1", "c1", 101)
    assert orders.get_order("o1") is None


def test_release_credit_twice_must_not_free_credit_twice() -> None:
    """Bug: a retried release (e.g. after a timeout) giving the customer extra credit."""
    customers = CustomerService()
    customers.register_customer("c1", 1000)
    customers.reserve_credit("c1", "o1", 400)
    customers.reserve_credit("c1", "o2", 600)
    assert customers.release_credit("c1", "o1") is True
    assert customers.release_credit("c1", "o1") is False
    assert customers.available_credit("c1") == 400


# -- cqrs ---------------------------------------------------------------------
def test_projecting_twice_must_not_apply_an_event_twice() -> None:
    """Bug: a projector that replays from the start instead of from its checkpoint."""
    write, view = CatalogWriteModel(), ProductListView()
    projector = CatalogProjector(write, view)
    write.create_product("p1", "Mug", "kitchen", 1200)
    write.adjust_stock("p1", 1)
    assert projector.project() == 2
    assert projector.project() == 0
    assert view.checkpoint() == 2
    assert len(view.list_category("kitchen")) == 1


def test_rejected_command_must_not_record_an_event() -> None:
    """Bug: appending the event before validating, so the read side shows a refused change."""
    write = CatalogWriteModel()
    write.create_product("p1", "Mug", "kitchen", 1200)
    with pytest.raises(CommandRejectedError):
        write.adjust_stock("p1", -1)
    assert write.last_position() == 1


# -- eventsourcing ------------------------------------------------------------
def test_stale_writer_cannot_overdraw_with_an_outdated_balance() -> None:
    """Bug: appending without the expected version lets two withdrawals both pass the balance check."""
    store = EventStore()
    accounts = AccountService(store)
    accounts.open_account("a1", "ann")
    accounts.deposit("a1", 1000)
    first, second = accounts.load("a1"), accounts.load("a1")  # two concurrent requests
    store.append("a1", first.version, first.withdraw(1000))
    with pytest.raises(ConcurrencyConflictError) as conflict:
        store.append("a1", second.version, second.withdraw(1000))
    assert (conflict.value.expected, conflict.value.actual) == (2, 3)
    assert accounts.balance("a1") == 0


def test_conflicting_append_must_write_none_of_its_events() -> None:
    """Bug: writing events one by one and failing half-way through a batch."""
    store = EventStore()
    store.append("s", 0, [MoneyDeposited(1)])
    with pytest.raises(ConcurrencyConflictError):
        store.append("s", 0, [MoneyDeposited(2), MoneyWithdrawn(1)])
    assert store.version("s") == 1
    assert len(store.read_all()) == 1


# -- idempotentconsumer -------------------------------------------------------
def _flaky_billing() -> Handler:
    """A billing handler whose first call fails after writing."""
    calls = {"n": 0}

    def billing(message: Message, tx: ConsumerTransaction) -> None:
        calls["n"] += 1
        tx.put("acct", tx.get("acct") + int(message.body))
        if calls["n"] == 1:
            raise ConnectionError("database timeout")

    return billing


def test_recording_the_id_before_the_effect_loses_the_effect_when_it_fails() -> None:
    """Bug: id recorded first; the effect fails; the redelivery is skipped; the charge is lost."""
    buggy = RecordFirstConsumer(_flaky_billing())
    with pytest.raises(ConnectionError):
        buggy.handle(Message("m1", "500"))
    assert buggy.handle(Message("m1", "500")) is False  # redelivery skipped...
    assert buggy.value("acct") == 0  # ...so the 500 is never charged

    fixed = IdempotentMessageConsumer(_flaky_billing(), FakeClock(), 60_000)
    with pytest.raises(ConnectionError):
        fixed.handle(Message("m1", "500"))
    assert fixed.handle(Message("m1", "500")) is True
    assert fixed.value("acct") == 500


def test_failed_handler_writes_must_not_leak_into_state() -> None:
    """Bug: applying writes as the handler makes them, so a failure leaves half an effect."""

    def handler(_message: Message, tx: ConsumerTransaction) -> None:
        tx.put("a", 1)
        raise RuntimeError("second write failed")

    consumer = IdempotentMessageConsumer(handler, FakeClock(), 1000)
    with pytest.raises(RuntimeError):
        consumer.handle(Message("m1", ""))
    assert consumer.value("a") == 0
    assert consumer.remembered() == 0


# -- deadletterqueue ----------------------------------------------------------
def test_poison_message_must_not_block_the_messages_behind_it() -> None:
    """Bug: retrying the head message in place, so one poison message stalls the queue."""
    queue, dlq = WorkQueue(), DeadLetterQueue()
    queue.publish("bad", "poison")
    queue.publish("good", "ok")

    def handler(message: QueueMessage) -> None:
        if message.body == "poison":
            raise ValueError("unparseable")

    consumer = RetryingConsumer(queue, dlq, handler, max_attempts=5)
    first, second = consumer.process_next(), consumer.process_next()
    assert first is not None and first.outcome is Outcome.RETRIED
    assert second is not None and (second.message_id, second.outcome) == ("good", Outcome.ACKED)


def test_redrive_must_reset_the_attempt_count() -> None:
    """Bug: redriving with the old attempt count, so the message dies again on its first try."""
    queue, dlq = WorkQueue(), DeadLetterQueue()
    queue.publish("m1", "x")
    broken = {"yes": True}

    def handler(_message: QueueMessage) -> None:
        if broken["yes"]:
            raise RuntimeError("bug")

    consumer = RetryingConsumer(queue, dlq, handler, max_attempts=2)
    consumer.drain()
    assert dlq.size() == 1
    dlq.redrive(queue)
    delivery = consumer.process_next()
    assert delivery is not None and (delivery.outcome, delivery.attempt) == (Outcome.RETRIED, 1)
