"""Database per Service: each service owns its data and hides it behind an API.

The order service must know whether a customer can afford an order. With one
shared database it would simply read the ``customers`` table. Here it cannot:
the customer service keeps its rows in a private store, and the only way in is
its public API (``reserve_credit`` / ``release_credit`` / ``available_credit``).

Why bother? Whoever reads a table depends on its schema and has to copy the
rules that keep it consistent. The customer team could not rename a column,
add a reservation rule or move to another database without breaking the order
team. :class:`SharedDatabaseOrderService` at the bottom shows such a copied
rule going wrong.

Both services run in one process here; in production each would be its own
deployable with its own database and the calls would cross the network.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass, field, replace
from enum import StrEnum


class UnknownCustomerError(LookupError):
    """The customer service has no customer with that id."""


class CreditLimitExceededError(Exception):
    """A reservation would take the customer over their credit limit."""


class UnknownOrderError(LookupError):
    """The order service has no order with that id."""


class OrderStatus(StrEnum):
    """Life cycle of an order."""

    PLACED = "PLACED"
    """Credit is reserved."""
    CANCELLED = "CANCELLED"
    """Credit was released."""


@dataclass(frozen=True)
class Order:
    """An order as the order service stores it."""

    order_id: str
    customer_id: str
    amount_cents: int
    status: OrderStatus = OrderStatus.PLACED


@dataclass
class _CustomerRow:
    """A row of the customer service's private table. Never leaves the service."""

    credit_limit_cents: int
    # order id -> reserved amount. Keyed by order so a reservation can be
    # released exactly once, whoever retries the call.
    reservations: dict[str, int] = field(default_factory=dict)


class CustomerService:
    """Owns customers and their credit. Other services use only the methods below."""

    def __init__(self) -> None:
        """Start with an empty private store."""
        # The leading underscore is the whole point: this dict is the
        # customer service's database and nobody else gets a reference to it.
        self._customers: dict[str, _CustomerRow] = {}

    def register_customer(self, customer_id: str, credit_limit_cents: int) -> None:
        """Add a customer with a credit limit (0 is allowed).

        Raises:
            ValueError: if the id is taken or the limit is negative.
        """
        if customer_id in self._customers:
            raise ValueError(f"customer {customer_id} already exists")
        if credit_limit_cents < 0:
            raise ValueError("credit limit must not be negative")
        self._customers[customer_id] = _CustomerRow(credit_limit_cents)

    def available_credit(self, customer_id: str) -> int:
        """Credit limit minus everything currently reserved.

        Raises:
            UnknownCustomerError: if the customer does not exist.
        """
        row = self._row(customer_id)
        return row.credit_limit_cents - sum(row.reservations.values())

    def reserve_credit(self, customer_id: str, order_id: str, amount_cents: int) -> None:
        """Reserve ``amount_cents`` of the customer's credit for ``order_id``.

        Reserving exactly the available credit is allowed.

        Raises:
            UnknownCustomerError: if the customer does not exist.
            ValueError: if the amount is not positive or the order already holds a reservation.
            CreditLimitExceededError: if the amount is more than the available credit.
        """
        row = self._row(customer_id)
        if amount_cents <= 0:
            raise ValueError("amount must be positive")
        if order_id in row.reservations:
            raise ValueError(f"order {order_id} already holds a reservation")
        available = self.available_credit(customer_id)
        if amount_cents > available:
            raise CreditLimitExceededError(
                f"customer {customer_id}: {amount_cents} requested, {available} available"
            )
        self._customers[customer_id].reservations[order_id] = amount_cents

    def release_credit(self, customer_id: str, order_id: str) -> bool:
        """Release the reservation held by ``order_id``; return whether there was one.

        Idempotent on purpose: a caller that retries after a timeout must not
        release credit twice, so a second call just returns ``False``.

        Raises:
            UnknownCustomerError: if the customer does not exist.
        """
        return self._row(customer_id).reservations.pop(order_id, None) is not None

    def _row(self, customer_id: str) -> _CustomerRow:
        try:
            return self._customers[customer_id]
        except KeyError:
            raise UnknownCustomerError(f"unknown customer {customer_id}") from None


class OrderService:
    """Owns orders. Asks the customer service for credit through its public API."""

    def __init__(self, customers: CustomerService) -> None:
        """Create the service; ``customers`` is the only way to reach customer data."""
        self._customers = customers
        self._orders: dict[str, Order] = {}  # the order service's own private store

    def place_order(self, order_id: str, customer_id: str, amount_cents: int) -> Order:
        """Reserve credit for the order and store it as ``PLACED``.

        Raises:
            ValueError: if the amount is not positive or the order id is already used.
            UnknownCustomerError: from the customer service.
            CreditLimitExceededError: from the customer service.
        """
        if amount_cents <= 0:
            raise ValueError("amount must be positive")
        if order_id in self._orders:
            raise ValueError(f"order {order_id} already exists")
        # The credit rule lives in the customer service; we only ask.
        # If this raises, nothing has been written on our side.
        self._customers.reserve_credit(customer_id, order_id, amount_cents)
        order = Order(order_id, customer_id, amount_cents)
        self._orders[order_id] = order
        return order

    def cancel_order(self, order_id: str) -> None:
        """Release the order's credit and mark it ``CANCELLED``.

        Raises:
            UnknownOrderError: if the order does not exist.
            ValueError: if the order is not ``PLACED``.
        """
        order = self._order(order_id)
        if order.status is not OrderStatus.PLACED:
            raise ValueError(f"order {order_id} is {order.status}")
        self._customers.release_credit(order.customer_id, order_id)
        self._orders[order_id] = replace(order, status=OrderStatus.CANCELLED)

    def order_status(self, order_id: str) -> OrderStatus:
        """Status of an order.

        Raises:
            UnknownOrderError: if the order does not exist.
        """
        return self._order(order_id).status

    def get_order(self, order_id: str) -> Order | None:
        """The order, or ``None``."""
        return self._orders.get(order_id)

    def _order(self, order_id: str) -> Order:
        try:
            return self._orders[order_id]
        except KeyError:
            raise UnknownOrderError(f"unknown order {order_id}") from None


# --------------------------------------------------------------------------
# Anti-pattern, kept for comparison: two services sharing one database.
# --------------------------------------------------------------------------
@dataclass
class SharedCustomerRow:
    """A customer row in the shared database, readable and writable by anyone."""

    credit_limit_cents: int
    reserved_cents: int = 0


class SharedDatabase:
    """One store for every service: the thing Database per Service avoids."""

    def __init__(self) -> None:
        """Create empty public tables."""
        #: Public on purpose: every service can read and write it.
        self.customers: dict[str, SharedCustomerRow] = {}
        #: order id -> amount.
        self.orders: dict[str, int] = {}

    def over_committed(self, customer_id: str) -> bool:
        """Whether more credit is reserved than the limit allows (a broken invariant)."""
        row = self.customers[customer_id]
        return row.reserved_cents > row.credit_limit_cents


class SharedDatabaseOrderService:
    """DO NOT COPY: an order service that reads the customer table directly.

    It re-implements the credit rule from memory as "amount <= limit" and
    forgets reservations that already exist, so two orders that each fit the
    limit are both accepted. Nothing fails loudly: the shared table simply ends
    up over-committed. The customer team cannot fix this on their side,
    because the wrong rule lives in somebody else's code.
    """

    def __init__(self, db: SharedDatabase) -> None:
        """Use the shared database ``db``."""
        self._db = db

    def place_order(self, order_id: str, customer_id: str, amount_cents: int) -> None:
        """Place an order by reading and writing the customer row directly.

        Raises:
            CreditLimitExceededError: only if this single order exceeds the limit.
        """
        row = self._db.customers[customer_id]
        if amount_cents > row.credit_limit_cents:  # the copied, outdated rule
            raise CreditLimitExceededError(f"{amount_cents} exceeds the limit")
        row.reserved_cents += amount_cents  # a second writer to the customer's column
        self._db.orders[order_id] = amount_cents


def main() -> None:
    """Demo: the order service reaches customer credit only through the customer service's API.

    The last lines show the anti-pattern this lesson avoids: a shared table that
    another service writes with an outdated rule.

    Run from ``designpatterns/python``::

        python3 -m microservices.databaseperservice.services
    """
    print("== Database per Service ==")
    customers = CustomerService()
    customers.register_customer("c1", credit_limit_cents=10_000)
    orders = OrderService(customers)
    orders.place_order("o-1", "c1", 6_000)
    print(f"place o-1 (6000) -> {orders.order_status('o-1')}, available credit {customers.available_credit('c1')}")
    # The customer service owns the rule, so it sees the existing reservation.
    try:
        orders.place_order("o-2", "c1", 6_000)
    except CreditLimitExceededError as exc:
        print(f"place o-2 (6000) -> error: {exc}; o-2 stored: {orders.get_order('o-2') is not None}")
    orders.cancel_order("o-1")
    print(f"cancel o-1 -> {orders.order_status('o-1')}, available credit {customers.available_credit('c1')}")
    print(f"release_credit for o-1 again -> {customers.release_credit('c1', 'o-1')} (nothing left to release)")
    try:
        orders.place_order("o-3", "c9", 100)
    except UnknownCustomerError as exc:
        print(f"place o-3 for unknown customer c9 -> error: {exc}")
    try:
        orders.order_status("o-9")
    except UnknownOrderError as exc:
        print(f"order_status('o-9') -> error: {exc}")

    # Anti-pattern: a shared table, written directly with a copied, outdated rule.
    shared = SharedDatabase()
    shared.customers["c1"] = SharedCustomerRow(credit_limit_cents=10_000)
    legacy = SharedDatabaseOrderService(shared)
    legacy.place_order("o-1", "c1", 6_000)
    legacy.place_order("o-2", "c1", 6_000)
    print(f"shared database, two 6000 orders -> both accepted, over_committed {shared.over_committed('c1')}")


if __name__ == "__main__":
    main()
