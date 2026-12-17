"""Unit tests for the State pattern (behavioral/state).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.state import InvalidTransitionError, Order

pytestmark = pytest.mark.unit


def test_new_order_starts_in_new() -> None:
    assert Order().state == "NEW"


def test_happy_path() -> None:
    order = Order()
    assert [order.pay(), order.ship(), order.deliver()] == ["PAID", "SHIPPED", "DELIVERED"]
    assert order.history == ["NEW", "PAID", "SHIPPED", "DELIVERED"]


@pytest.mark.parametrize("events", [["cancel"], ["pay", "cancel"]])
def test_cancel_allowed_from_new_and_paid(events: list[str]) -> None:
    order = Order()
    for event in events:
        order.handle(event)
    assert order.state == "CANCELLED"


@pytest.mark.parametrize(
    ("setup", "bad_event"),
    [
        ([], "ship"),
        ([], "deliver"),
        (["pay"], "pay"),
        (["pay", "ship"], "cancel"),
        (["pay", "ship", "deliver"], "pay"),
        (["cancel"], "pay"),
    ],
)
def test_invalid_event_raises_and_keeps_state(setup: list[str], bad_event: str) -> None:
    order = Order()
    for event in setup:
        order.handle(event)
    before = order.state
    with pytest.raises(InvalidTransitionError):
        order.handle(bad_event)
    assert order.state == before


def test_unknown_event_is_invalid() -> None:
    with pytest.raises(InvalidTransitionError, match="unknown event"):
        Order().handle("refund")


def test_restore_jumps_to_named_state() -> None:
    order = Order()
    order.pay()
    order.restore("NEW")
    assert order.state == "NEW"
    with pytest.raises(ValueError):
        order.restore("LOST")
