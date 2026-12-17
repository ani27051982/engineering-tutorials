"""Regression: every case in fixtures/regression/visitor.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from behavioral.visitor import (
    TAX_PERCENT,
    InvalidItemError,
    ShippingVisitor,
    ShoppingCart,
    TaxVisitor,
    WeightVisitor,
    create_item,
)
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

DATA = load_fixture("visitor")


def test_tax_rates_match_fixture() -> None:
    assert TAX_PERCENT == DATA["tax_percent"]


@pytest.mark.parametrize("case", DATA["cases"], ids=lambda c: c["name"])
def test_visitor_case(case: dict[str, Any]) -> None:
    try:
        cart = ShoppingCart()
        for item in case["items"]:
            cart.add(create_item(item["kind"], item["name"], item["price_cents"], item["weight_grams"]))
    except InvalidItemError:
        assert case["expected"] == "error"
        return
    tax, shipping, weight = TaxVisitor(), ShippingVisitor(), WeightVisitor()
    for visitor in (tax, shipping, weight):
        cart.accept(visitor)
    assert {
        "tax_cents": tax.per_item_cents(),
        "tax_total_cents": tax.total_cents(),
        "shipping_cents": shipping.per_item_cents(),
        "shipping_total_cents": shipping.total_cents(),
        "weight_total_grams": weight.total_grams(),
    } == case["expected"]
