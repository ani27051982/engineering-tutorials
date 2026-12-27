"""API Composition: answer one query by calling several services and joining the results.

Data is split across services (users, orders, recommendations), so no single
database can answer "show me order o-1 with the customer's name and some
recommendations". A composer calls each owner and joins the answers in memory.

Two rules make a composer predictable:

* **Every part is called exactly once**, whatever happens to the others. In
  production the calls are a parallel fan-out (all in flight at once, total
  latency = the slowest call, not the sum); here they run one after another
  in-process but with the same semantics: failures are judged only after
  every call has returned.
* **Required vs optional.** A failed *required* part fails the request
  (:class:`CompositionError`). A failed *optional* part gives a partial
  response: its value is ``None`` and its name goes into ``errors``.

Behaviour matches ``fixtures/regression/apicomposition.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Any, Protocol


@dataclass(frozen=True)
class PartFailure:
    """One part that failed, and why."""

    part: str
    message: str


class CompositionError(Exception):
    """A required part failed, so the whole composition failed."""

    def __init__(self, part: str, cause: Exception) -> None:
        """Remember the first failed required part and its error."""
        super().__init__(f"required part {part!r} failed: {cause}")
        self.part = part
        self.cause = cause


@dataclass(frozen=True)
class Composition:
    """The result of :meth:`ApiComposer.compose`.

    ``values`` maps part name to value; a failed optional part is absent.
    ``errors`` lists failed optional parts in part order.
    """

    values: dict[str, Any]
    errors: list[PartFailure] = field(default_factory=list)


@dataclass(frozen=True)
class _Part:
    name: str
    required: bool
    fetch: Callable[[], Any]


class ApiComposer:
    """Generic composer: register parts, then :meth:`compose` them."""

    def __init__(self) -> None:
        """Create a composer with no parts."""
        self._parts: list[_Part] = []

    def add_part(self, name: str, required: bool, fetch: Callable[[], Any]) -> ApiComposer:
        """Add a part. ``fetch`` calls one downstream service.

        Raises:
            ValueError: if a part with this name already exists.
        """
        if any(p.name == name for p in self._parts):
            raise ValueError(f"duplicate part {name!r}")
        self._parts.append(_Part(name, required, fetch))
        return self

    def compose(self) -> Composition:
        """Call every part once, in order, then judge the failures.

        Raises:
            CompositionError: naming the first failed required part.
        """
        values: dict[str, Any] = {}
        failures: list[tuple[_Part, Exception]] = []
        for part in self._parts:
            # No early exit: a parallel fan-out has already sent every request
            # before the first one fails, and callers rely on that.
            try:
                values[part.name] = part.fetch()
            except Exception as error:  # noqa: BLE001 - any downstream failure counts
                failures.append((part, error))
        for part, cause in failures:
            if part.required:
                raise CompositionError(part.name, cause) from cause
        return Composition(values, [PartFailure(p.name, str(e)) for p, e in failures])


@dataclass(frozen=True)
class User:
    """A customer, owned by the user service."""

    id: str
    name: str


@dataclass(frozen=True)
class OrderLine:
    """One line of an order. Money in integer cents."""

    sku: str
    quantity: int
    unit_price_cents: int


@dataclass(frozen=True)
class Order:
    """An order, owned by the order service."""

    id: str
    user_id: str
    items: list[OrderLine]


class UserService(Protocol):
    """Downstream: user profiles."""

    def get_user(self, user_id: str) -> User:
        """Return the user or raise."""
        ...


class OrderService(Protocol):
    """Downstream: orders."""

    def get_order(self, order_id: str) -> Order:
        """Return the order or raise."""
        ...


class RecommendationService(Protocol):
    """Downstream: product recommendations (nice to have)."""

    def recommend(self, user_id: str) -> list[str]:
        """Return recommended skus (possibly empty) or raise."""
        ...


@dataclass(frozen=True)
class OrderDetails:
    """The composed response of the order-details endpoint.

    ``recommendations`` is ``None`` when that optional part failed, and
    ``errors`` then names it. ``[]`` means "nothing to recommend", which is a
    success.
    """

    order_id: str
    user_name: str
    items: list[OrderLine]
    total_cents: int
    item_count: int
    recommendations: list[str] | None
    errors: list[str]


class OrderDetailsComposer:
    """The order-details endpoint: user (required) + order (required) + recommendations (optional)."""

    def __init__(self, users: UserService, orders: OrderService, recommendations: RecommendationService) -> None:
        """Wire the three downstream services."""
        self._users = users
        self._orders = orders
        self._recommendations = recommendations

    def get_order_details(self, user_id: str, order_id: str) -> OrderDetails:
        """Compose the details of ``order_id`` for ``user_id``.

        The three calls are independent (each needs only the request's ids),
        which is what makes a parallel fan-out possible.

        Raises:
            CompositionError: if the user or the order cannot be fetched, or the order
                belongs to another user.
        """

        def own_order() -> Order:
            order = self._orders.get_order(order_id)
            # Order ids can be guessed, so being signed in is not enough. The answer
            # is the same as for an unknown order: it must not confirm the id exists.
            if order.user_id != user_id:
                raise LookupError(f"no order {order_id}")
            return order

        composition = (
            ApiComposer()
            .add_part("user", True, lambda: self._users.get_user(user_id))
            .add_part("order", True, own_order)
            .add_part("recommendations", False, lambda: self._recommendations.recommend(user_id))
            .compose()
        )
        user: User = composition.values["user"]
        order: Order = composition.values["order"]
        return OrderDetails(
            order_id=order_id,
            user_name=user.name,
            items=list(order.items),
            total_cents=sum(line.quantity * line.unit_price_cents for line in order.items),
            item_count=sum(line.quantity for line in order.items),
            recommendations=composition.values.get("recommendations"),
            errors=[failure.part for failure in composition.errors],
        )


def main() -> None:
    """Demo: compose order details from three services; an optional part may fail, a required one may not.

    The downstream services are small in-memory fakes defined inside the demo.

    Run from ``designpatterns/python``::

        python3 -m microservices.apicomposition.api_composition
    """
    print("== API Composition (order details) ==")

    class Users:
        def get_user(self, user_id: str) -> User:
            if user_id != "u1":
                raise LookupError(f"no user {user_id}")
            return User("u1", "Ana")

    class Orders:
        def get_order(self, order_id: str) -> Order:
            return Order(order_id, "u1", [OrderLine("book", 2, 1_250), OrderLine("pen", 3, 199)])

    class Recommendations:
        def __init__(self) -> None:
            self.up = True

        def recommend(self, user_id: str) -> list[str]:
            if not self.up:
                raise TimeoutError("recommendation service timed out")
            return ["notebook", "ink"]

    recommendations = Recommendations()
    composer = OrderDetailsComposer(Users(), Orders(), recommendations)
    details = composer.get_order_details("u1", "o-9")
    print(f"all services up -> {details.user_name}, {details.item_count} items, total {details.total_cents} cents, "
          f"recommendations {details.recommendations}, errors {details.errors}")
    # The optional part fails: the answer is still useful, and says what is missing.
    recommendations.up = False
    degraded = composer.get_order_details("u1", "o-9")
    print(f"recommendations down -> total {degraded.total_cents} cents, recommendations "
          f"{degraded.recommendations}, errors {degraded.errors}")
    # A required part fails: there is no meaningful answer, so the whole call fails.
    try:
        composer.get_order_details("u2", "o-9")
    except CompositionError as exc:
        print(f"unknown user -> error: {exc}")
    generic = ApiComposer().add_part("a", True, lambda: 1).add_part("b", False, lambda: 1 // 0).compose()
    print(f"ApiComposer with a failing optional part -> values {generic.values}, errors {generic.errors}")


if __name__ == "__main__":
    main()
