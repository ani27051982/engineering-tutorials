"""Integration: a saga whose steps call the facade's subsystems directly.

The facade's ``place_order`` hard-codes its own clean-up. A saga makes the
same steps and compensations explicit, which is what you need once the
subsystems are separate services.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.saga import Saga, SagaStatus, SagaStep
from structural.facade import Inventory, PaymentGateway, ShippingService

pytestmark = pytest.mark.integration


def order_saga(
    inventory: Inventory, payments: PaymentGateway, shipping: ShippingService, card: str, address: str
) -> Saga:
    # Each step stores what its compensation needs (payment id, tracking no.).
    state: dict[str, str] = {}

    def charge() -> None:
        state["payment_id"] = payments.charge(card, 2 * 1250)

    def ship() -> None:
        state["tracking"] = shipping.ship(address)

    return Saga(
        [
            SagaStep("reserve_stock", lambda: inventory.reserve("book", 2), lambda: inventory.release("book", 2)),
            SagaStep("charge_card", charge, lambda: payments.refund(state["payment_id"])),
            SagaStep("ship", ship, lambda: shipping.cancel(state["tracking"])),
        ]
    )


def test_successful_saga_reserves_charges_and_ships() -> None:
    inventory, payments, shipping = Inventory({"book": 5}), PaymentGateway(), ShippingService()
    result = order_saga(inventory, payments, shipping, "4242", "1 Main St").run()
    assert result.status is SagaStatus.COMPLETED
    assert inventory.available("book") == 3
    assert payments.captured_total() == 2500
    assert len(shipping.shipments) == 1


def test_declined_payment_compensates_and_restores_stock() -> None:
    inventory, payments, shipping = Inventory({"book": 5}), PaymentGateway({"0000"}), ShippingService()
    result = order_saga(inventory, payments, shipping, "0000", "1 Main St").run()
    assert result.status is SagaStatus.COMPENSATED
    assert result.log == ["do:reserve_stock", "fail:charge_card", "undo:reserve_stock"]
    assert inventory.available("book") == 5
    assert payments.captured_total() == 0
    assert shipping.shipments == {}


def test_shipping_failure_refunds_and_restores_stock() -> None:
    inventory, payments, shipping = Inventory({"book": 5}), PaymentGateway(), ShippingService()
    result = order_saga(inventory, payments, shipping, "4242", "").run()
    assert result.status is SagaStatus.COMPENSATED
    assert result.log[-2:] == ["undo:charge_card", "undo:reserve_stock"]
    assert inventory.available("book") == 5
    assert payments.captured_total() == 0
