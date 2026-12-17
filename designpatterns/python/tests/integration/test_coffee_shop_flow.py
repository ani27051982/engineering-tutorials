"""Integration: factory + decorator + strategy + builder in one small flow.

A customer orders coffees (Decorator), a promotion prices them (Strategy),
a receipt is sent through the channel they chose (Factory Method), and the
receipt is also posted to an accounting API (Builder).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json

import pytest

from behavioral.strategy import Checkout, PercentageDiscount, RegularPricing
from creational.builder import HttpRequestBuilder
from creational.factorymethod import NotificationFactory
from structural.decorator import make_beverage

pytestmark = pytest.mark.integration


def place_coffee_order(
    base: str, addons: list[str], quantity: int, checkout: Checkout, channel: str
) -> tuple[str, str]:
    """Run the whole flow; return the customer receipt and the accounting request body."""
    drink = make_beverage(base, addons)
    total = checkout.total(drink.cost(), quantity)
    message = f"{quantity} x {drink.description()} = {total} cents"
    receipt = NotificationFactory().create(channel).send("ann", message)
    request = (
        HttpRequestBuilder()
        .method("POST")
        .url("https://accounting.example.com/sales")
        .header("Content-Type", "application/json")
        .body(json.dumps({"item": drink.description(), "quantity": quantity, "total_cents": total}))
        .build()
    )
    assert request.body is not None
    return receipt, request.body


def test_regular_price_by_email() -> None:
    receipt, body = place_coffee_order("espresso", ["milk"], 2, Checkout(RegularPricing()), "email")
    assert receipt == "EMAIL to ann: 2 x Espresso, Milk = 500 cents"
    assert json.loads(body) == {"item": "Espresso, Milk", "quantity": 2, "total_cents": 500}


def test_happy_hour_discount_by_sms() -> None:
    receipt, _ = place_coffee_order(
        "house_blend", ["milk", "sugar", "whip"], 3, Checkout(PercentageDiscount(15)), "sms"
    )
    # 290 * 3 = 870; 15% off = 739.5 -> rounds half up to 740.
    assert receipt == "SMS to ann: 3 x House Blend, Milk, Sugar, Whip = 740 cents"
