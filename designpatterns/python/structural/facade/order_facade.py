"""Facade: one simple ``place_order`` call over three subsystems.

Placing an order touches an ``Inventory`` (reserve stock), a ``PaymentGateway``
(charge the customer) and a ``ShippingService`` (create a shipment). Each has
its own API and failure modes. ``OrderFacade`` hides the sequence and the
clean-up on failure behind one method. The subsystems stay public, so advanced
callers (like the saga tutorial) can still use them directly.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass


class OrderError(Exception):
    """Base class for errors raised by the order subsystems and facade."""


class OutOfStockError(OrderError):
    """Not enough units of a SKU are available."""


class PaymentDeclinedError(OrderError):
    """The payment gateway refused the charge."""


class ShippingError(OrderError):
    """A shipment could not be created."""


class Inventory:
    """Subsystem: stock levels per SKU."""

    def __init__(self, stock: dict[str, int]) -> None:
        """Start with a copy of ``stock`` (SKU -> units available)."""
        self._stock = dict(stock)

    def available(self, sku: str) -> int:
        """Return units of ``sku`` currently available (0 for unknown SKUs)."""
        return self._stock.get(sku, 0)

    def reserve(self, sku: str, quantity: int) -> None:
        """Take ``quantity`` units out of stock.

        Raises:
            ValueError: if ``quantity`` is not positive.
            OutOfStockError: if fewer than ``quantity`` units are available.
        """
        if quantity <= 0:
            raise ValueError("quantity must be positive")
        if self.available(sku) < quantity:
            raise OutOfStockError(f"only {self.available(sku)} of {sku} left, wanted {quantity}")
        self._stock[sku] -= quantity

    def release(self, sku: str, quantity: int) -> None:
        """Put ``quantity`` units back (the compensation for :meth:`reserve`)."""
        self._stock[sku] = self._stock.get(sku, 0) + quantity


class PaymentGateway:
    """Subsystem: charges and refunds. Cards in ``declined_cards`` always fail."""

    def __init__(self, declined_cards: set[str] | None = None) -> None:
        """Create a gateway; charges to any card in ``declined_cards`` are declined."""
        self._declined = set(declined_cards or ())
        self._charges: dict[str, int] = {}  # payment id -> amount still captured
        self._next_id = 1

    def charge(self, card: str, amount_cents: int) -> str:
        """Charge ``amount_cents`` to ``card`` and return a payment id.

        Raises:
            ValueError: if the amount is negative.
            PaymentDeclinedError: if the card is declined.
        """
        if amount_cents < 0:
            raise ValueError("amount must not be negative")
        if card in self._declined:
            raise PaymentDeclinedError(f"card {card} declined")
        payment_id = f"pay-{self._next_id}"
        self._next_id += 1
        self._charges[payment_id] = amount_cents
        return payment_id

    def refund(self, payment_id: str) -> None:
        """Refund a charge. Refunding twice is a no-op (idempotent compensation)."""
        self._charges.pop(payment_id, None)

    def captured_total(self) -> int:
        """Return the sum of all charges that were not refunded."""
        return sum(self._charges.values())


class ShippingService:
    """Subsystem: creates shipments and hands out tracking numbers."""

    def __init__(self) -> None:
        """Create a service with no shipments."""
        self.shipments: dict[str, str] = {}  # tracking number -> address
        self._next_id = 1

    def ship(self, address: str) -> str:
        """Create a shipment to ``address`` and return its tracking number.

        Raises:
            ShippingError: if the address is blank.
        """
        if not address.strip():
            raise ShippingError("shipping address is required")
        tracking = f"trk-{self._next_id}"
        self._next_id += 1
        self.shipments[tracking] = address
        return tracking

    def cancel(self, tracking: str) -> None:
        """Cancel a shipment (no-op if unknown)."""
        self.shipments.pop(tracking, None)


@dataclass(frozen=True)
class OrderReceipt:
    """What a successful :meth:`OrderFacade.place_order` returns."""

    order_id: str
    payment_id: str
    tracking_number: str
    total_cents: int


class OrderFacade:
    """Facade: ``place_order`` coordinates inventory, payment and shipping."""

    def __init__(
        self,
        inventory: Inventory,
        payments: PaymentGateway,
        shipping: ShippingService,
        prices: dict[str, int],
    ) -> None:
        """Wire the facade to its subsystems and a price list (SKU -> cents)."""
        self.inventory = inventory
        self.payments = payments
        self.shipping = shipping
        self._prices = dict(prices)
        self._next_order = 1

    def place_order(self, sku: str, quantity: int, card: str, address: str) -> OrderReceipt:
        """Reserve stock, charge the card, ship, and return a receipt.

        On failure every step already done is undone in reverse order, so the
        subsystems end up exactly as before the call, and the error is re-raised.

        Raises:
            KeyError: if ``sku`` has no price.
            OrderError: (a subclass) from whichever subsystem failed. Any other
                error a subsystem raises is undone and re-raised the same way.
                If the refund itself fails, its error is raised instead (with
                the first one as ``__context__``): the card is still charged.
        """
        if sku not in self._prices:
            raise KeyError(f"no price for {sku!r}")
        total = self._prices[sku] * quantity

        self.inventory.reserve(sku, quantity)
        try:
            payment_id = self.payments.charge(card, total)
        except Exception:  # any failure, not only an OrderError, must be undone
            self.inventory.release(sku, quantity)
            raise
        try:
            tracking = self.shipping.ship(address)
        except Exception:  # any failure, not only an OrderError, must be undone
            try:
                self.payments.refund(payment_id)
            finally:  # a refund can fail too; the stock must come back even then
                self.inventory.release(sku, quantity)
            raise

        order_id = f"ord-{self._next_order}"
        self._next_order += 1
        return OrderReceipt(order_id, payment_id, tracking, total)


def main() -> None:
    """Demo: one ``place_order`` call, and how a failure leaves every subsystem as it was.

    Run from ``designpatterns/python``::

        python3 -m structural.facade.order_facade
    """
    print("== Facade (OrderFacade) ==")
    inventory = Inventory({"book": 5, "pen": 1})
    payments = PaymentGateway(declined_cards={"4000-0000"})
    shipping = ShippingService()
    shop = OrderFacade(inventory, payments, shipping, prices={"book": 1_250, "pen": 199})

    receipt = shop.place_order("book", 2, "4242-4242", "1 Main St")
    print(f"place_order('book', 2, ...) -> {receipt}")
    print(f"  stock book={inventory.available('book')}, captured={payments.captured_total()} cents")
    # A declined card: the reserved stock is released again before the error escapes.
    try:
        shop.place_order("book", 1, "4000-0000", "1 Main St")
    except PaymentDeclinedError as exc:
        print(f"place_order with a declined card -> error: {exc}; stock book={inventory.available('book')}")
    # Shipping fails last: payment is refunded and stock released, in reverse order.
    try:
        shop.place_order("pen", 1, "4242-4242", "   ")
    except ShippingError as exc:
        print(
            f"place_order with a blank address -> error: {exc}; "
            f"stock pen={inventory.available('pen')}, captured={payments.captured_total()} cents"
        )
    try:
        shop.place_order("pen", 2, "4242-4242", "1 Main St")
    except OutOfStockError as exc:
        print(f"place_order('pen', 2, ...) -> error: {exc}")
    try:
        shop.place_order("lamp", 1, "4242-4242", "1 Main St")
    except KeyError as exc:
        print(f"place_order('lamp', ...) -> error: {exc.args[0]}")
    print(f"shipments -> {shipping.shipments}")


if __name__ == "__main__":
    main()
