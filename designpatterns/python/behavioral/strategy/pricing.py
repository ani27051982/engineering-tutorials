"""Strategy: swap the pricing rule without touching the checkout.

Each strategy turns a unit price and a quantity into a total in integer cents.
``Checkout`` holds one strategy and delegates to it; changing the promotion is
a matter of handing it a different object.

All maths is integer maths so results match ``fixtures/regression/strategy.json``
exactly; with floating point 30% off 45 cents (31.5) comes out as 31, not 32.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any, Protocol


class PricingStrategy(Protocol):
    """Interface every pricing rule implements."""

    def price(self, unit_cents: int, quantity: int) -> int:
        """Return the total for ``quantity`` items at ``unit_cents`` each."""
        ...


def _check_inputs(unit_cents: int, quantity: int) -> None:
    if unit_cents < 0 or quantity < 0:
        raise ValueError("unit price and quantity must not be negative")


class RegularPricing:
    """No discount: ``unit * quantity``."""

    def price(self, unit_cents: int, quantity: int) -> int:
        """Return the undiscounted total."""
        _check_inputs(unit_cents, quantity)
        return unit_cents * quantity


class PercentageDiscount:
    """``percent`` % off the whole order, rounded half up to the cent."""

    def __init__(self, percent: int) -> None:
        """Create a discount of ``percent`` (0..100).

        Raises:
            ValueError: if ``percent`` is outside 0..100.
        """
        if not 0 <= percent <= 100:
            raise ValueError("percent must be between 0 and 100")
        self.percent = percent

    def price(self, unit_cents: int, quantity: int) -> int:
        """Return the discounted total.

        ``(base * (100 - p) + 50) // 100`` is "multiply, then divide by 100
        rounding half up", done without floats. Example: 333 * 85 = 28305;
        (28305 + 50) // 100 = 283.
        """
        _check_inputs(unit_cents, quantity)
        base = unit_cents * quantity
        return (base * (100 - self.percent) + 50) // 100


class BulkDiscount:
    """From ``threshold`` items on, every item costs ``discount_cents`` less."""

    def __init__(self, threshold: int, discount_cents: int) -> None:
        """Create a bulk rule.

        Raises:
            ValueError: if ``threshold`` < 1 or ``discount_cents`` < 0.
        """
        if threshold < 1 or discount_cents < 0:
            raise ValueError("threshold must be >= 1 and discount_cents >= 0")
        self.threshold = threshold
        self.discount_cents = discount_cents

    def price(self, unit_cents: int, quantity: int) -> int:
        """Return the total, discounted per unit when ``quantity >= threshold``.

        The discounted unit price is floored at 0 so a large discount can never
        produce a negative total.
        """
        _check_inputs(unit_cents, quantity)
        if quantity >= self.threshold:
            return max(0, unit_cents - self.discount_cents) * quantity
        return unit_cents * quantity


def create_strategy(name: str, params: dict[str, Any]) -> PricingStrategy:
    """Build a strategy from its fixture name and parameters.

    Raises:
        ValueError: for an unknown strategy name.
    """
    if name == "regular":
        return RegularPricing()
    if name == "percentage":
        return PercentageDiscount(int(params["percent"]))
    if name == "bulk":
        return BulkDiscount(int(params["threshold"]), int(params["discount_cents"]))
    raise ValueError(f"unknown pricing strategy {name!r}")


class Checkout:
    """Context: prices orders with whatever strategy it currently holds."""

    def __init__(self, strategy: PricingStrategy) -> None:
        """Start with ``strategy``."""
        self._strategy = strategy

    def set_strategy(self, strategy: PricingStrategy) -> None:
        """Swap the pricing rule at run time."""
        self._strategy = strategy

    def total(self, unit_cents: int, quantity: int) -> int:
        """Return the total according to the current strategy."""
        return self._strategy.price(unit_cents, quantity)


def main() -> None:
    """Demo: one ``Checkout`` priced with three strategies swapped at run time.

    Run from ``designpatterns/python``::

        python3 -m behavioral.strategy.pricing
    """
    print("== Strategy (pricing) ==")
    checkout = Checkout(RegularPricing())
    print(f"regular: 12 x 333 cents -> {checkout.total(333, 12)}")
    # Same checkout object, different rule: only the strategy changes.
    checkout.set_strategy(PercentageDiscount(15))
    print(f"15% off: 1 x 333 cents -> {checkout.total(333, 1)} (rounded half up, integer maths)")
    checkout.set_strategy(BulkDiscount(threshold=10, discount_cents=50))
    print(f"bulk (10+ items, 50 off each): 9 x 333 -> {checkout.total(333, 9)}, 10 x 333 -> {checkout.total(333, 10)}")
    checkout.set_strategy(create_strategy("bulk", {"threshold": 1, "discount_cents": 500}))
    print(f"bulk with a discount above the price (edge case) -> {checkout.total(333, 3)} (floored at 0)")
    print(f"zero items -> {checkout.total(333, 0)}")
    try:
        create_strategy("half-price", {})
    except ValueError as exc:
        print(f"create_strategy('half-price') -> error: {exc}")
    try:
        PercentageDiscount(150)
    except ValueError as exc:
        print(f"PercentageDiscount(150) -> error: {exc}")


if __name__ == "__main__":
    main()
