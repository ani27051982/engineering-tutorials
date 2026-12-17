"""Visitor: new operations over a shopping cart without editing the item classes.

The *elements* are ``Book``, ``Electronics`` and ``Food``. Each has one method
for the pattern, ``accept(visitor)``, which calls the visitor method for its
own kind: ``visitor.visit_book(self)`` and so on. That is *double dispatch*:
which code runs depends on both the item's type (chosen by ``accept``) and the
visitor's type (chosen by the object you pass in).

An operation over the cart is a visitor: ``TaxVisitor``, ``ShippingVisitor``
and ``WeightVisitor``. ``WeightVisitor`` is the "added later" operation: it
needed no change to any item class. The price you pay is the other direction:
adding a fourth item kind means adding a method to every visitor.

All amounts are integer cents and grams. Results match
``fixtures/regression/visitor.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from abc import ABC, abstractmethod
from dataclasses import dataclass

TAX_PERCENT = {"book": 0, "electronics": 18, "food": 5}


class InvalidItemError(ValueError):
    """Raised for an empty name, a negative price or weight, or an unknown kind."""


class CartVisitor(ABC):
    """One operation over the cart: one method per item kind."""

    @abstractmethod
    def visit_book(self, book: Book) -> None:
        """Handle a book."""

    @abstractmethod
    def visit_electronics(self, item: Electronics) -> None:
        """Handle an electronics item."""

    @abstractmethod
    def visit_food(self, item: Food) -> None:
        """Handle a food item."""


@dataclass(frozen=True)
class CartItem(ABC):
    """Common data of every item; subclasses add ``accept``."""

    name: str
    price_cents: int
    weight_grams: int

    def __post_init__(self) -> None:
        """Validate once, so every visitor can trust the data."""
        if not self.name:
            raise InvalidItemError("name must not be empty")
        if self.price_cents < 0 or self.weight_grams < 0:
            raise InvalidItemError(f"{self.name}: price and weight must not be negative")

    @abstractmethod
    def accept(self, visitor: CartVisitor) -> None:
        """Call the visitor method for this item's kind (the double-dispatch step)."""


@dataclass(frozen=True)
class Book(CartItem):
    """A book: no tax, cheap shipping."""

    def accept(self, visitor: CartVisitor) -> None:
        """Dispatch to ``visit_book``."""
        visitor.visit_book(self)


@dataclass(frozen=True)
class Electronics(CartItem):
    """An electronics item: full tax, shipping by the started kilogram."""

    def accept(self, visitor: CartVisitor) -> None:
        """Dispatch to ``visit_electronics``."""
        visitor.visit_electronics(self)


@dataclass(frozen=True)
class Food(CartItem):
    """A food item: reduced tax, shipping by the started 100 g with a minimum."""

    def accept(self, visitor: CartVisitor) -> None:
        """Dispatch to ``visit_food``."""
        visitor.visit_food(self)


_KINDS: dict[str, type[CartItem]] = {"book": Book, "electronics": Electronics, "food": Food}


def create_item(kind: str, name: str, price_cents: int, weight_grams: int) -> CartItem:
    """Build an item from its kind name (``book``, ``electronics``, ``food``).

    Raises:
        InvalidItemError: for an unknown kind or invalid data.
    """
    if kind not in _KINDS:
        raise InvalidItemError(f"unknown item kind {kind!r}")
    return _KINDS[kind](name, price_cents, weight_grams)


class ShoppingCart:
    """The object structure: holds items and walks a visitor over them in order."""

    def __init__(self) -> None:
        """Start empty."""
        self._items: list[CartItem] = []

    def add(self, item: CartItem) -> ShoppingCart:
        """Append ``item``; returns the cart so calls can be chained."""
        self._items.append(item)
        return self

    def items(self) -> list[CartItem]:
        """A copy of the items, in insertion order."""
        return list(self._items)

    def accept(self, visitor: CartVisitor) -> None:
        """Let ``visitor`` see every item, in insertion order."""
        for item in self._items:
            item.accept(visitor)


def _percent_half_up(amount: int, percent: int) -> int:
    # Integer "round half up": add half the divisor before dividing.
    return (amount * percent + 50) // 100


def _ceil_div(a: int, b: int) -> int:
    return -(-a // b)


class TaxVisitor(CartVisitor):
    """Tax per item: book 0 %, electronics 18 %, food 5 %, rounded half up per item.

    Rounding each item (not the sum) is what a till does: two 10-cent food
    items pay 1 + 1 cents, not round(0.5 + 0.5) = 1.
    """

    def __init__(self) -> None:
        """Start with no items seen."""
        self._amounts: list[int] = []

    def visit_book(self, book: Book) -> None:
        """Books are tax free."""
        self._amounts.append(_percent_half_up(book.price_cents, TAX_PERCENT["book"]))

    def visit_electronics(self, item: Electronics) -> None:
        """18 %."""
        self._amounts.append(_percent_half_up(item.price_cents, TAX_PERCENT["electronics"]))

    def visit_food(self, item: Food) -> None:
        """5 %."""
        self._amounts.append(_percent_half_up(item.price_cents, TAX_PERCENT["food"]))

    def per_item_cents(self) -> list[int]:
        """Tax of each visited item, in visit order."""
        return list(self._amounts)

    def total_cents(self) -> int:
        """Sum of the already rounded item taxes."""
        return sum(self._amounts)


class ShippingVisitor(CartVisitor):
    """Shipping per item, by kind and weight.

    * book: 199 up to 500 g, 399 above;
    * electronics: 499 plus 100 per started kilogram;
    * food: 25 per started 100 g, at least 150.
    """

    def __init__(self) -> None:
        """Start with no items seen."""
        self._amounts: list[int] = []

    def visit_book(self, book: Book) -> None:
        """Two flat rates around 500 g."""
        self._amounts.append(199 if book.weight_grams <= 500 else 399)

    def visit_electronics(self, item: Electronics) -> None:
        """Base fee plus a fee per started kilogram."""
        self._amounts.append(499 + 100 * _ceil_div(item.weight_grams, 1000))

    def visit_food(self, item: Food) -> None:
        """Per started 100 g, with a minimum charge."""
        self._amounts.append(max(150, 25 * _ceil_div(item.weight_grams, 100)))

    def per_item_cents(self) -> list[int]:
        """Shipping of each visited item, in visit order."""
        return list(self._amounts)

    def total_cents(self) -> int:
        """Sum of the item shipping costs."""
        return sum(self._amounts)


class WeightVisitor(CartVisitor):
    """Total weight: an operation added without touching any item class."""

    def __init__(self) -> None:
        """Start at 0 g."""
        self._grams = 0

    def visit_book(self, book: Book) -> None:
        """Add the book's weight."""
        self._grams += book.weight_grams

    def visit_electronics(self, item: Electronics) -> None:
        """Add the item's weight."""
        self._grams += item.weight_grams

    def visit_food(self, item: Food) -> None:
        """Add the item's weight."""
        self._grams += item.weight_grams

    def total_grams(self) -> int:
        """Weight of everything visited."""
        return self._grams


def main() -> None:
    """Demo: three visitors (tax, shipping, weight) walk one cart without changing the item classes.

    Run from ``designpatterns/python``::

        python3 -m behavioral.visitor.cart
    """
    print("== Visitor (shopping cart) ==")
    cart = ShoppingCart()
    cart.add(Book("Dune", 1_999, 450)).add(Electronics("Headphones", 8_999, 1_200))
    cart.add(create_item("food", "Coffee beans", 1_250, 250))
    print(f"items -> {[f'{type(i).__name__}:{i.name}' for i in cart.items()]}")
    tax = TaxVisitor()
    cart.accept(tax)
    print(f"TaxVisitor -> per item {tax.per_item_cents()}, total {tax.total_cents()} cents")
    shipping = ShippingVisitor()
    cart.accept(shipping)
    print(f"ShippingVisitor -> per item {shipping.per_item_cents()}, total {shipping.total_cents()} cents")
    # Added later: a new operation is a new visitor, no item class changed.
    weight = WeightVisitor()
    cart.accept(weight)
    print(f"WeightVisitor -> {weight.total_grams()} g")
    empty = TaxVisitor()
    ShoppingCart().accept(empty)
    print(f"TaxVisitor on an empty cart (edge case) -> {empty.total_cents()} cents")
    try:
        create_item("toy", "Kite", 500, 100)
    except InvalidItemError as exc:
        print(f"create_item('toy', ...) -> error: {exc}")
    try:
        Book("Free", -1, 100)
    except InvalidItemError as exc:
        print(f"Book with a negative price -> error: {exc}")


if __name__ == "__main__":
    main()
