"""Unit tests for Database per Service (microservices/databaseperservice).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.databaseperservice import (
    CreditLimitExceededError,
    CustomerService,
    Order,
    OrderService,
    OrderStatus,
    SharedCustomerRow,
    SharedDatabase,
    SharedDatabaseOrderService,
    UnknownCustomerError,
    UnknownOrderError,
)

pytestmark = pytest.mark.unit


def services(limit: int = 10000) -> tuple[CustomerService, OrderService]:
    customers = CustomerService()
    customers.register_customer("c1", limit)
    return customers, OrderService(customers)


def test_place_order_reserves_credit_through_the_customer_api() -> None:
    customers, orders = services()
    order = orders.place_order("o1", "c1", 6000)
    assert order == Order("o1", "c1", 6000, OrderStatus.PLACED)
    assert customers.available_credit("c1") == 4000


def test_reserving_exactly_the_available_credit_is_allowed() -> None:
    customers, orders = services(5000)
    orders.place_order("o1", "c1", 5000)
    assert customers.available_credit("c1") == 0


def test_credit_exceeded_stores_nothing() -> None:
    customers, orders = services(5000)
    orders.place_order("o1", "c1", 3000)
    with pytest.raises(CreditLimitExceededError):
        orders.place_order("o2", "c1", 2001)
    assert orders.get_order("o2") is None
    assert customers.available_credit("c1") == 2000


def test_unknown_customer_is_rejected() -> None:
    _, orders = services()
    with pytest.raises(UnknownCustomerError):
        orders.place_order("o1", "ghost", 100)
    with pytest.raises(UnknownOrderError):
        orders.order_status("o1")


def test_cancel_releases_credit_and_cannot_repeat() -> None:
    customers, orders = services(5000)
    orders.place_order("o1", "c1", 5000)
    orders.cancel_order("o1")
    assert orders.order_status("o1") is OrderStatus.CANCELLED
    assert customers.available_credit("c1") == 5000
    with pytest.raises(ValueError):
        orders.cancel_order("o1")
    with pytest.raises(UnknownOrderError):
        orders.cancel_order("nope")


@pytest.mark.parametrize("amount", [0, -1])
def test_non_positive_amount_is_rejected(amount: int) -> None:
    _, orders = services()
    with pytest.raises(ValueError):
        orders.place_order("o1", "c1", amount)


def test_order_ids_are_unique_even_after_cancel() -> None:
    _, orders = services()
    orders.place_order("o1", "c1", 100)
    orders.cancel_order("o1")
    with pytest.raises(ValueError):
        orders.place_order("o1", "c1", 100)


def test_customer_registration_rules() -> None:
    customers = CustomerService()
    customers.register_customer("c0", 0)
    with pytest.raises(ValueError):
        customers.register_customer("c0", 10)
    with pytest.raises(ValueError):
        customers.register_customer("c1", -1)
    with pytest.raises(UnknownCustomerError):
        customers.available_credit("c1")


def test_reservation_rules_on_the_customer_api() -> None:
    customers = CustomerService()
    customers.register_customer("c1", 1000)
    customers.reserve_credit("c1", "r1", 600)
    with pytest.raises(ValueError):
        customers.reserve_credit("c1", "r1", 1)  # one reservation per order
    with pytest.raises(ValueError):
        customers.reserve_credit("c1", "r2", 0)
    assert customers.release_credit("c1", "r1") is True
    assert customers.release_credit("c1", "r1") is False
    with pytest.raises(UnknownCustomerError):
        customers.release_credit("ghost", "r1")


def test_order_service_needs_nothing_but_the_customer_api() -> None:
    calls: list[tuple[str, ...]] = []

    class CustomerApiSpy:
        """Has only the two public calls; no table to read."""

        def reserve_credit(self, customer_id: str, order_id: str, amount_cents: int) -> None:
            calls.append(("reserve", customer_id, order_id, str(amount_cents)))

        def release_credit(self, customer_id: str, order_id: str) -> bool:
            calls.append(("release", customer_id, order_id))
            return True

    orders = OrderService(CustomerApiSpy())  # type: ignore[arg-type]
    orders.place_order("o1", "c1", 700)
    orders.cancel_order("o1")
    assert calls == [("reserve", "c1", "o1", "700"), ("release", "c1", "o1")]


def test_shared_database_lets_the_order_service_over_commit() -> None:
    db = SharedDatabase()
    db.customers["c1"] = SharedCustomerRow(10000)
    service = SharedDatabaseOrderService(db)
    service.place_order("o1", "c1", 6000)
    assert not db.over_committed("c1")
    service.place_order("o2", "c1", 6000)
    assert db.over_committed("c1")
    with pytest.raises(CreditLimitExceededError):
        service.place_order("o3", "c1", 10001)
