"""Unit tests for the Visitor pattern (behavioral/visitor).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.visitor import (
    Book,
    CartVisitor,
    Electronics,
    Food,
    InvalidItemError,
    ShippingVisitor,
    ShoppingCart,
    TaxVisitor,
    WeightVisitor,
    create_item,
)

pytestmark = pytest.mark.unit


class RecordingVisitor(CartVisitor):
    """Records which visit method ran, to prove the double dispatch."""

    def __init__(self) -> None:
        self.calls: list[str] = []

    def visit_book(self, book: Book) -> None:
        self.calls.append(f"book:{book.name}")

    def visit_electronics(self, item: Electronics) -> None:
        self.calls.append(f"electronics:{item.name}")

    def visit_food(self, item: Food) -> None:
        self.calls.append(f"food:{item.name}")


def sample_cart() -> ShoppingCart:
    return ShoppingCart().add(Book("Dune", 1999, 400)).add(Electronics("Headphones", 4999, 250)).add(
        Food("Coffee", 1250, 1000)
    )


def test_accept_calls_the_method_for_the_items_own_kind_in_cart_order() -> None:
    visitor = RecordingVisitor()
    sample_cart().accept(visitor)
    assert visitor.calls == ["book:Dune", "electronics:Headphones", "food:Coffee"]


def test_tax_rates_per_kind_and_total() -> None:
    tax = TaxVisitor()
    sample_cart().accept(tax)
    assert tax.per_item_cents() == [0, 900, 63]  # 4999 * 18% = 899.82 -> 900; 1250 * 5% = 62.5 -> 63
    assert tax.total_cents() == 963


def test_tax_rounds_half_up() -> None:
    tax = TaxVisitor()
    ShoppingCart().add(Electronics("Cable", 250, 1)).add(Food("Gum", 10, 1)).add(Food("Bit", 9, 1)).accept(tax)
    assert tax.per_item_cents() == [45, 1, 0]  # 45.0, 0.5 -> 1, 0.45 -> 0


@pytest.mark.parametrize(
    ("item", "expected"),
    [
        (Book("b", 1, 500), 199),
        (Book("b", 1, 501), 399),
        (Electronics("e", 1, 0), 499),
        (Electronics("e", 1, 1), 599),
        (Electronics("e", 1, 1000), 599),
        (Electronics("e", 1, 1001), 699),
        (Food("f", 1, 0), 150),
        (Food("f", 1, 600), 150),
        (Food("f", 1, 601), 175),
    ],
)
def test_shipping_boundaries(item: Book | Electronics | Food, expected: int) -> None:
    shipping = ShippingVisitor()
    item.accept(shipping)
    assert shipping.per_item_cents() == [expected]


def test_weight_visitor_is_a_new_operation_without_touching_items() -> None:
    weight = WeightVisitor()
    sample_cart().accept(weight)
    assert weight.total_grams() == 1650


def test_empty_cart_gives_zero_totals() -> None:
    tax, shipping = TaxVisitor(), ShippingVisitor()
    cart = ShoppingCart()
    cart.accept(tax)
    cart.accept(shipping)
    assert (tax.per_item_cents(), tax.total_cents(), shipping.total_cents()) == ([], 0, 0)


def test_items_returns_a_copy_in_insertion_order() -> None:
    cart = sample_cart()
    items = cart.items()
    items.clear()
    assert [i.name for i in cart.items()] == ["Dune", "Headphones", "Coffee"]


@pytest.mark.parametrize(
    ("kind", "name", "price", "weight"),
    [("book", "", 1, 1), ("food", "x", -1, 1), ("electronics", "x", 1, -1), ("toy", "Ball", 1, 1)],
)
def test_invalid_items_are_rejected(kind: str, name: str, price: int, weight: int) -> None:
    with pytest.raises(InvalidItemError):
        create_item(kind, name, price, weight)


def test_create_item_builds_the_right_class() -> None:
    assert isinstance(create_item("food", "Tea", 300, 100), Food)
    assert create_item("book", "Dune", 1999, 400) == Book("Dune", 1999, 400)
