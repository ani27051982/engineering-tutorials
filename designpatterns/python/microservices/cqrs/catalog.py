"""CQRS (Command Query Responsibility Segregation) for a product catalogue.

Writes and reads have different needs. The write side must enforce rules
("price must be positive", "stock cannot go below zero") on a model shaped
for that job. The read side wants a list that is cheap to show ("all kitchen
products with price and an in-stock flag") and does not care about rules.

So there are two models:

* :class:`CatalogWriteModel` takes commands, validates them against its own
  state and records what happened as events in an append-only log.
* :class:`ProductListView` is a denormalised read model. It is changed only by
  :class:`CatalogProjector`, which applies events it has not seen yet.

The read side is *eventually consistent*: after a command, the view shows the
old data until :meth:`CatalogProjector.project` runs. Here that step is
explicit so tests can observe the stale read; in production a background
worker runs it continuously and the lag is usually milliseconds.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass, replace


class CommandRejectedError(Exception):
    """The write model refused a command; no event was recorded."""


@dataclass(frozen=True)
class ProductCreated:
    """A product was added (stock starts at 0)."""

    position: int
    sku: str
    name: str
    category: str
    price_cents: int


@dataclass(frozen=True)
class PriceChanged:
    """A product's price was set."""

    position: int
    sku: str
    price_cents: int


@dataclass(frozen=True)
class StockAdjusted:
    """Stock changed by ``delta``; ``quantity`` is the level afterwards."""

    position: int
    sku: str
    delta: int
    quantity: int


#: Any event the write model records.
CatalogEvent = ProductCreated | PriceChanged | StockAdjusted


@dataclass
class _Product:
    """Write-side state: only what validation needs."""

    price_cents: int
    stock: int = 0


class CatalogWriteModel:
    """Validates commands and appends the resulting events."""

    def __init__(self) -> None:
        """Start with no products and an empty event log."""
        self._products: dict[str, _Product] = {}
        self._events: list[CatalogEvent] = []

    def create_product(self, sku: str, name: str, category: str, price_cents: int) -> None:
        """Add a product with stock 0.

        Raises:
            CommandRejectedError: for an empty sku/name/category, a price <= 0 or a known sku.
        """
        if not sku or not name or not category:
            raise CommandRejectedError("sku, name and category are required")
        self._require_positive_price(price_cents)
        if sku in self._products:
            raise CommandRejectedError(f"product {sku} already exists")
        self._products[sku] = _Product(price_cents)
        self._events.append(ProductCreated(self._next_position(), sku, name, category, price_cents))

    def change_price(self, sku: str, price_cents: int) -> None:
        """Set a new price (the same price is accepted and recorded).

        Raises:
            CommandRejectedError: for an unknown sku or a price <= 0.
        """
        product = self._product(sku)
        self._require_positive_price(price_cents)
        product.price_cents = price_cents
        self._events.append(PriceChanged(self._next_position(), sku, price_cents))

    def adjust_stock(self, sku: str, delta: int) -> None:
        """Add (positive) or remove (negative) stock.

        Raises:
            CommandRejectedError: for an unknown sku, ``delta == 0`` or stock going below 0.
        """
        product = self._product(sku)
        if delta == 0:
            raise CommandRejectedError("delta must not be 0")
        if product.stock + delta < 0:
            raise CommandRejectedError(f"only {product.stock} of {sku} in stock")
        product.stock += delta
        self._events.append(StockAdjusted(self._next_position(), sku, delta, product.stock))

    def events_after(self, position: int) -> list[CatalogEvent]:
        """Events with a position greater than ``position``, oldest first."""
        # Positions are 1-based and gap-free, so position n is index n - 1.
        return list(self._events[max(position, 0):])

    def last_position(self) -> int:
        """Position of the newest event (0 when there is none)."""
        return len(self._events)

    def _next_position(self) -> int:
        return len(self._events) + 1

    def _product(self, sku: str) -> _Product:
        try:
            return self._products[sku]
        except KeyError:
            raise CommandRejectedError(f"unknown product {sku}") from None

    @staticmethod
    def _require_positive_price(price_cents: int) -> None:
        if price_cents <= 0:
            raise CommandRejectedError("price must be positive")


@dataclass(frozen=True)
class ProductRow:
    """One line of the product list, ready to display."""

    sku: str
    name: str
    price_cents: int
    in_stock: bool


class ProductListView:
    """The read model: product rows grouped by category, updated only by events."""

    def __init__(self) -> None:
        """Start empty, having applied no event."""
        # category -> sku -> row. Shaped for the query, not for the rules.
        self._by_category: dict[str, dict[str, ProductRow]] = {}
        self._category_of: dict[str, str] = {}
        self._checkpoint = 0

    def apply(self, event: CatalogEvent) -> None:
        """Fold one event into the view and move the checkpoint to its position."""
        match event:
            case ProductCreated(sku=sku, name=name, category=category, price_cents=price):
                self._category_of[sku] = category
                self._by_category.setdefault(category, {})[sku] = ProductRow(sku, name, price, False)
            case PriceChanged(sku=sku, price_cents=price):
                self._update(sku, price_cents=price)
            case StockAdjusted(sku=sku, quantity=quantity):
                # The event carries the resulting level, so the view needs no stock arithmetic.
                self._update(sku, in_stock=quantity > 0)
        self._checkpoint = event.position

    def list_category(self, category: str) -> list[ProductRow]:
        """Rows of ``category`` sorted by sku; empty for an unknown category."""
        rows = self._by_category.get(category, {})
        return [rows[sku] for sku in sorted(rows)]

    def categories(self) -> list[str]:
        """Every category with at least one product, sorted."""
        return sorted(c for c, rows in self._by_category.items() if rows)

    def checkpoint(self) -> int:
        """Position of the last applied event."""
        return self._checkpoint

    def _update(self, sku: str, **changes: int | bool) -> None:
        rows = self._by_category[self._category_of[sku]]
        rows[sku] = replace(rows[sku], **changes)


class CatalogProjector:
    """Copies new events from the write model's log into the read model."""

    def __init__(self, write_model: CatalogWriteModel, view: ProductListView) -> None:
        """Project from ``write_model`` into ``view``."""
        self._write_model = write_model
        self._view = view

    def project(self) -> int:
        """Apply every event after the view's checkpoint; return how many.

        Reading from the checkpoint (not from the start) is what makes a
        second call apply nothing: each event changes the view exactly once.
        """
        events = self._write_model.events_after(self._view.checkpoint())
        for event in events:
            self._view.apply(event)
        return len(events)

    def lag(self) -> int:
        """How many events the view has not seen yet."""
        return self._write_model.last_position() - self._view.checkpoint()


def main() -> None:
    """Demo: commands change the write model, a projector feeds the read model, and the view can lag.

    Run from ``designpatterns/python``::

        python3 -m microservices.cqrs.catalog
    """
    print("== CQRS (product catalogue) ==")
    write = CatalogWriteModel()
    view = ProductListView()
    projector = CatalogProjector(write, view)
    write.create_product("lamp-1", "Desk lamp", "home", 2_999)
    write.create_product("mug-1", "Mug", "kitchen", 899)
    write.adjust_stock("lamp-1", 5)
    print(f"3 commands -> last position {write.last_position()}, view lag {projector.lag()}")
    # Until the projector runs, queries still see the old (empty) view: eventual consistency.
    print(f"list_category('home') before projecting -> {view.list_category('home')}")
    print(f"project() -> applied {projector.project()}, checkpoint {view.checkpoint()}")
    print(f"categories() -> {view.categories()}")
    print(f"list_category('home') -> {view.list_category('home')}")
    write.change_price("mug-1", 1_099)
    projector.project()
    print(f"change_price('mug-1', 1099), project -> {view.list_category('kitchen')}")
    print(f"project() again -> applied {projector.project()} (idempotent: nothing new)")
    print(f"list_category('garden') (edge case) -> {view.list_category('garden')}")
    try:
        write.adjust_stock("mug-1", -1)
    except CommandRejectedError as exc:
        print(f"adjust_stock('mug-1', -1) with 0 in stock -> error: {exc}")
    try:
        write.create_product("lamp-1", "Lamp", "home", 100)
    except CommandRejectedError as exc:
        print(f"create_product('lamp-1', ...) again -> error: {exc}")
    try:
        write.change_price("lamp-1", 0)
    except CommandRejectedError as exc:
        print(f"change_price('lamp-1', 0) -> error: {exc}")
    print(f"rejected commands recorded no event -> last position {write.last_position()}")


if __name__ == "__main__":
    main()
