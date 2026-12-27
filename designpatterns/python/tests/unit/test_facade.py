"""Unit tests for the Facade pattern (structural/facade).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from structural.facade import (
    Inventory,
    OrderFacade,
    OutOfStockError,
    PaymentDeclinedError,
    PaymentGateway,
    ShippingError,
    ShippingService,
)

pytestmark = pytest.mark.unit


def make_facade(declined: set[str] | None = None) -> OrderFacade:
    return OrderFacade(
        Inventory({"book": 5}),
        PaymentGateway(declined_cards=declined),
        ShippingService(),
        prices={"book": 1250},
    )


def test_place_order_happy_path() -> None:
    facade = make_facade()
    receipt = facade.place_order("book", 2, card="4242", address="1 Main St")
    assert receipt.total_cents == 2500
    assert receipt.order_id == "ord-1"
    assert facade.inventory.available("book") == 3
    assert facade.payments.captured_total() == 2500
    assert facade.shipping.shipments == {receipt.tracking_number: "1 Main St"}


def test_order_ids_increase() -> None:
    facade = make_facade()
    ids = [facade.place_order("book", 1, "4242", "x").order_id for _ in range(2)]
    assert ids == ["ord-1", "ord-2"]


def test_out_of_stock_changes_nothing() -> None:
    facade = make_facade()
    with pytest.raises(OutOfStockError):
        facade.place_order("book", 6, "4242", "1 Main St")
    assert facade.inventory.available("book") == 5
    assert facade.payments.captured_total() == 0


def test_declined_payment_releases_stock() -> None:
    facade = make_facade(declined={"0000"})
    with pytest.raises(PaymentDeclinedError):
        facade.place_order("book", 2, "0000", "1 Main St")
    assert facade.inventory.available("book") == 5


def test_shipping_failure_refunds_and_releases_stock() -> None:
    facade = make_facade()
    with pytest.raises(ShippingError):
        facade.place_order("book", 2, "4242", "   ")
    assert facade.inventory.available("book") == 5
    assert facade.payments.captured_total() == 0
    assert facade.shipping.shipments == {}


class BrokenShipping(ShippingService):
    def ship(self, address: str) -> str:
        raise RuntimeError("label printer is offline")


def test_an_unexpected_error_is_undone_too() -> None:
    facade = OrderFacade(Inventory({"book": 5}), PaymentGateway(), BrokenShipping(), prices={"book": 1250})
    with pytest.raises(RuntimeError):
        facade.place_order("book", 2, "4242", "1 Main St")
    assert facade.inventory.available("book") == 5
    assert facade.payments.captured_total() == 0

    broken_price = OrderFacade(Inventory({"book": 5}), PaymentGateway(), ShippingService(), prices={"book": -1})
    with pytest.raises(ValueError):
        broken_price.place_order("book", 2, "4242", "1 Main St")
    assert broken_price.inventory.available("book") == 5


def test_a_failing_refund_does_not_keep_the_stock_reserved() -> None:
    class RefundsDown(PaymentGateway):
        def refund(self, payment_id: str) -> None:
            raise ConnectionError(f"cannot refund {payment_id}")

    facade = OrderFacade(Inventory({"book": 5}), RefundsDown(), BrokenShipping(), prices={"book": 1250})
    with pytest.raises(ConnectionError, match="cannot refund pay-1") as failure:
        facade.place_order("book", 2, "4242", "1 Main St")
    assert facade.inventory.available("book") == 5
    assert isinstance(failure.value.__context__, RuntimeError)  # the first error is still there


def test_unknown_sku_is_rejected_before_any_side_effect() -> None:
    facade = make_facade()
    with pytest.raises(KeyError):
        facade.place_order("pen", 1, "4242", "x")
    assert facade.payments.captured_total() == 0


def test_inventory_rejects_non_positive_quantity() -> None:
    with pytest.raises(ValueError):
        Inventory({"book": 1}).reserve("book", 0)


def test_refund_is_idempotent() -> None:
    payments = PaymentGateway()
    payment_id = payments.charge("4242", 100)
    payments.refund(payment_id)
    payments.refund(payment_id)
    assert payments.captured_total() == 0
