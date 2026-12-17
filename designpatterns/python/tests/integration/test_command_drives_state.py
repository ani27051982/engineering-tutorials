"""Integration: Command objects drive the order State machine, with undo/redo.

The generic ``CommandHistory`` from the command tutorial works unchanged on a
completely different receiver: the ``Order`` from the state tutorial.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.command import CommandHistory
from behavioral.state import InvalidTransitionError, Order

pytestmark = pytest.mark.integration


class OrderEventCommand:
    """Applies one lifecycle event; undo restores the state it replaced."""

    def __init__(self, order: Order, event: str) -> None:
        self._order = order
        self._event = event
        self._previous: str | None = None

    def execute(self) -> None:
        previous = self._order.state
        self._order.handle(self._event)  # raises before we record anything
        self._previous = previous

    def undo(self) -> None:
        assert self._previous is not None, "undo before execute"
        self._order.restore(self._previous)


def test_events_can_be_undone_and_redone() -> None:
    order, history = Order(), CommandHistory()
    for event in ("pay", "ship"):
        history.execute(OrderEventCommand(order, event))
    assert order.state == "SHIPPED"

    history.undo()
    assert order.state == "PAID"
    history.undo()
    assert order.state == "NEW"
    history.redo()
    assert order.state == "PAID"


def test_invalid_event_is_not_recorded_and_state_is_unchanged() -> None:
    order, history = Order(), CommandHistory()
    with pytest.raises(InvalidTransitionError):
        history.execute(OrderEventCommand(order, "ship"))
    assert order.state == "NEW"
    assert not history.can_undo()


def test_undo_reopens_paths_the_state_machine_had_closed() -> None:
    order, history = Order(), CommandHistory()
    history.execute(OrderEventCommand(order, "cancel"))
    with pytest.raises(InvalidTransitionError):
        order.pay()
    history.undo()
    history.execute(OrderEventCommand(order, "pay"))
    assert order.state == "PAID"
    assert not history.can_redo()  # the new command cleared the cancelled branch
