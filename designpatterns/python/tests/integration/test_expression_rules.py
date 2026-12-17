"""Integration: Interpreter expressions as Strategy pricing rules and inside a new Visitor.

1. ``ExpressionPricing`` adapts a parsed expression (variables ``unit`` and
   ``qty``) to the strategy lesson's ``PricingStrategy`` protocol, so a rule
   written as text in a config file drops into the existing ``Checkout``.
2. ``ExpressionShippingVisitor`` is a new cart operation (no item class
   changes) whose per-kind rules are expressions over ``price`` and ``weight``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.interpreter import Expression, ExpressionSyntaxError, parse
from behavioral.strategy import BulkDiscount, Checkout, PercentageDiscount
from behavioral.visitor import Book, CartItem, CartVisitor, Electronics, Food, ShippingVisitor, ShoppingCart

pytestmark = pytest.mark.integration


class ExpressionPricing:
    """A pricing strategy whose formula is an interpreted expression over ``unit`` and ``qty``."""

    def __init__(self, rule: str) -> None:
        self._tree = parse(rule)  # parse once; evaluate per order line

    def price(self, unit_cents: int, quantity: int) -> int:
        return self._tree.evaluate({"unit": unit_cents, "qty": quantity})


class ExpressionShippingVisitor(CartVisitor):
    """Shipping from per-kind expression rules over ``price`` and ``weight``."""

    def __init__(self, rules: dict[str, str]) -> None:
        self._rules: dict[str, Expression] = {kind: parse(rule) for kind, rule in rules.items()}
        self.per_item: list[int] = []

    def _charge(self, kind: str, item: CartItem) -> None:
        self.per_item.append(self._rules[kind].evaluate({"price": item.price_cents, "weight": item.weight_grams}))

    def visit_book(self, book: Book) -> None:
        self._charge("book", book)

    def visit_electronics(self, item: Electronics) -> None:
        self._charge("electronics", item)

    def visit_food(self, item: Food) -> None:
        self._charge("food", item)


def test_expression_rule_is_a_drop_in_pricing_strategy() -> None:
    every_tenth_free = ExpressionPricing("unit * qty - qty / 10 * unit")
    checkout = Checkout(every_tenth_free)
    assert checkout.total(1000, 25) == 23000  # 25 units, 2 free
    assert checkout.total(1000, 9) == 9000
    checkout.set_strategy(PercentageDiscount(10))
    assert checkout.total(1000, 25) == 22500


def test_expression_matches_the_built_in_bulk_strategy_above_the_threshold() -> None:
    as_text = ExpressionPricing("(unit - 100) * qty")
    for qty in (10, 11, 50):
        assert Checkout(as_text).total(1000, qty) == Checkout(BulkDiscount(10, 100)).total(1000, qty)


def test_a_bad_rule_is_rejected_when_it_is_loaded_not_at_checkout() -> None:
    with pytest.raises(ExpressionSyntaxError):
        ExpressionPricing("unit * * qty")


def test_shipping_rules_as_expressions_in_a_new_visitor() -> None:
    cart = (
        ShoppingCart()
        .add(Book("Dune", 1999, 400))
        .add(Electronics("Headphones", 4999, 250))
        .add(Food("Coffee beans", 1250, 1000))
    )
    promo = ExpressionShippingVisitor(
        {"book": "199 + weight / 1000 * 100", "electronics": "price / 100 + 300", "food": "weight / 100 * 30"}
    )
    standard = ShippingVisitor()
    cart.accept(promo)
    cart.accept(standard)
    assert promo.per_item == [199, 349, 300]
    assert standard.per_item_cents() == [199, 599, 250]
    assert sum(promo.per_item) - standard.total_cents() == -200
