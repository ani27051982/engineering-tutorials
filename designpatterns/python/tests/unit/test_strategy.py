"""Unit tests for the Strategy pattern (behavioral/strategy).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.strategy import (
    BulkDiscount,
    Checkout,
    PercentageDiscount,
    RegularPricing,
    create_strategy,
)

pytestmark = pytest.mark.unit


def test_regular_pricing() -> None:
    assert RegularPricing().price(1999, 3) == 5997


@pytest.mark.parametrize(
    ("percent", "unit", "qty", "expected"),
    [
        (10, 1999, 3, 5397),  # 5997 * 0.9 = 5397.3 -> 5397
        (15, 333, 1, 283),  # 283.05 -> 283
        (50, 1, 1, 1),  # 0.5 rounds half UP -> 1
        (100, 999, 2, 0),
        (0, 500, 1, 500),
    ],
)
def test_percentage_discount_rounds_half_up(percent: int, unit: int, qty: int, expected: int) -> None:
    assert PercentageDiscount(percent).price(unit, qty) == expected


@pytest.mark.parametrize("percent", [-1, 101])
def test_percentage_out_of_range(percent: int) -> None:
    with pytest.raises(ValueError):
        PercentageDiscount(percent)


def test_bulk_discount_applies_from_threshold() -> None:
    bulk = BulkDiscount(threshold=10, discount_cents=100)
    assert bulk.price(1000, 9) == 9000
    assert bulk.price(1000, 10) == 9000
    assert bulk.price(1000, 11) == 9900


def test_bulk_discount_never_goes_negative() -> None:
    assert BulkDiscount(threshold=1, discount_cents=500).price(300, 2) == 0


def test_bulk_rejects_bad_parameters() -> None:
    with pytest.raises(ValueError):
        BulkDiscount(threshold=0, discount_cents=1)


def test_negative_inputs_are_rejected() -> None:
    with pytest.raises(ValueError):
        RegularPricing().price(-1, 1)


def test_checkout_swaps_strategy_at_runtime() -> None:
    checkout = Checkout(RegularPricing())
    assert checkout.total(1000, 2) == 2000
    checkout.set_strategy(PercentageDiscount(25))
    assert checkout.total(1000, 2) == 1500


def test_create_strategy_by_name() -> None:
    assert isinstance(create_strategy("bulk", {"threshold": 2, "discount_cents": 1}), BulkDiscount)
    with pytest.raises(ValueError):
        create_strategy("free", {})
