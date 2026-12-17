"""State: an order whose behaviour depends on its lifecycle stage.

Lifecycle::

    NEW --pay--> PAID --ship--> SHIPPED --deliver--> DELIVERED
     |            |
     +--cancel----+--> CANCELLED

Each stage is its own class. A state answers only the events that are legal
for it and returns the next state; everything else falls through to the base
class, which raises ``InvalidTransitionError``. The ``Order`` (the *context*)
never branches on its state name, so adding a stage means adding a class, not
editing a big ``if/elif`` chain.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

EVENTS = ("pay", "ship", "deliver", "cancel")


class InvalidTransitionError(Exception):
    """Raised when an event is not allowed in the current state."""


class OrderState:
    """Base state: every event is invalid unless a subclass overrides it."""

    #: Upper-case state name, as used in the fixtures.
    name = "?"

    def _reject(self, event: str) -> OrderState:
        raise InvalidTransitionError(f"cannot {event} an order that is {self.name}")

    def pay(self) -> OrderState:
        """Handle ``pay``; return the next state."""
        return self._reject("pay")

    def ship(self) -> OrderState:
        """Handle ``ship``; return the next state."""
        return self._reject("ship")

    def deliver(self) -> OrderState:
        """Handle ``deliver``; return the next state."""
        return self._reject("deliver")

    def cancel(self) -> OrderState:
        """Handle ``cancel``; return the next state."""
        return self._reject("cancel")

    def is_terminal(self) -> bool:
        """Return whether no further event is accepted."""
        return False


class NewState(OrderState):
    """Order created, not paid. Can be paid or cancelled."""

    name = "NEW"

    def pay(self) -> OrderState:
        return PAID

    def cancel(self) -> OrderState:
        return CANCELLED


class PaidState(OrderState):
    """Paid, not yet shipped. Can be shipped or cancelled (refund)."""

    name = "PAID"

    def ship(self) -> OrderState:
        return SHIPPED

    def cancel(self) -> OrderState:
        return CANCELLED


class ShippedState(OrderState):
    """In transit. Can only be delivered; too late to cancel."""

    name = "SHIPPED"

    def deliver(self) -> OrderState:
        return DELIVERED


class DeliveredState(OrderState):
    """Terminal: delivered."""

    name = "DELIVERED"

    def is_terminal(self) -> bool:
        return True


class CancelledState(OrderState):
    """Terminal: cancelled."""

    name = "CANCELLED"

    def is_terminal(self) -> bool:
        return True


# States hold no per-order data, so one shared instance of each is enough
# (the Flyweight idea). Per-order data lives in the Order context.
NEW = NewState()
PAID = PaidState()
SHIPPED = ShippedState()
DELIVERED = DeliveredState()
CANCELLED = CancelledState()
_BY_NAME = {s.name: s for s in (NEW, PAID, SHIPPED, DELIVERED, CANCELLED)}


class Order:
    """Context: delegates every event to its current state object."""

    def __init__(self, order_id: str = "order") -> None:
        """Create an order in state NEW."""
        self.order_id = order_id
        self._state: OrderState = NEW
        #: State names visited, starting with ``"NEW"``.
        self.history: list[str] = [NEW.name]

    @property
    def state(self) -> str:
        """Current state name, e.g. ``"PAID"``."""
        return self._state.name

    def handle(self, event: str) -> str:
        """Apply ``event`` (``pay``, ``ship``, ``deliver`` or ``cancel``) and return the new state name.

        Raises:
            InvalidTransitionError: if the event is unknown or not allowed now.
                The state is left unchanged.
        """
        if event not in EVENTS:
            raise InvalidTransitionError(f"unknown event {event!r}")
        # getattr maps the event name to the state's method; the state decides.
        next_state: OrderState = getattr(self._state, event)()
        self._state = next_state
        self.history.append(next_state.name)
        return next_state.name

    def pay(self) -> str:
        """Shortcut for ``handle("pay")``."""
        return self.handle("pay")

    def ship(self) -> str:
        """Shortcut for ``handle("ship")``."""
        return self.handle("ship")

    def deliver(self) -> str:
        """Shortcut for ``handle("deliver")``."""
        return self.handle("deliver")

    def cancel(self) -> str:
        """Shortcut for ``handle("cancel")``."""
        return self.handle("cancel")

    def restore(self, state_name: str) -> None:
        """Jump back to a previously visited state (used by undo commands).

        This bypasses the transition rules on purpose: it is a *memento*
        restore, not a business event. Only names of real states are accepted.

        Raises:
            ValueError: for an unknown state name.
        """
        if state_name not in _BY_NAME:
            raise ValueError(f"unknown state {state_name!r}")
        self._state = _BY_NAME[state_name]
        self.history.append(state_name)


def main() -> None:
    """Demo: walk an order through its lifecycle and try transitions that are not allowed.

    Run from ``designpatterns/python``::

        python3 -m behavioral.state.order_state
    """
    print("== State (order lifecycle) ==")
    order = Order("ord-1")
    print(f"new order -> {order.state}")
    for event in ("pay", "ship", "deliver"):
        print(f"{event} -> {order.handle(event)}")
    print(f"history -> {order.history}")
    # Each state object rejects events it does not handle; the order is unchanged.
    try:
        order.cancel()
    except InvalidTransitionError as exc:
        print(f"cancel a delivered order -> error: {exc} (state still {order.state})")
    cancelled = Order("ord-2")
    cancelled.pay()
    print(f"ord-2: pay, cancel -> {cancelled.cancel()} (terminal: {CANCELLED.is_terminal()})")
    try:
        cancelled.handle("refund")
    except InvalidTransitionError as exc:
        print(f"handle('refund') -> error: {exc}")
    # restore() is the memento-style escape hatch used by undo, not a business event.
    cancelled.restore("PAID")
    print(f"restore('PAID') -> {cancelled.state}, history {cancelled.history}")


if __name__ == "__main__":
    main()
