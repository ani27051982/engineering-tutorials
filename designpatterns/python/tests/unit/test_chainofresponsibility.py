"""Unit tests for Chain of Responsibility (behavioral/chainofresponsibility).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.chainofresponsibility import (
    REJECTED,
    Approver,
    Director,
    InvalidAmountError,
    Manager,
    TeamLead,
    default_chain,
)

pytestmark = pytest.mark.unit


def test_default_chain_order_and_limits() -> None:
    names, limits = [], []
    handler: Approver | None = default_chain()
    while handler is not None:
        names.append(handler.name)
        limits.append(handler.limit_cents)
        handler = handler.next_handler()
    assert names == ["TeamLead", "Manager", "Director"]
    assert limits == [100_000, 500_000, 2_000_000]


@pytest.mark.parametrize(
    ("amount", "approver", "path"),
    [
        (0, "TeamLead", ("TeamLead",)),
        (100_000, "TeamLead", ("TeamLead",)),
        (100_001, "Manager", ("TeamLead", "Manager")),
        (500_000, "Manager", ("TeamLead", "Manager")),
        (2_000_000, "Director", ("TeamLead", "Manager", "Director")),
    ],
)
def test_each_handler_approves_within_its_inclusive_limit(amount: int, approver: str, path: tuple[str, ...]) -> None:
    result = default_chain().approve(amount)
    assert result.approved_by == approver
    assert result.path == path
    assert result.approved


def test_amount_over_every_limit_is_rejected_with_full_path() -> None:
    result = default_chain().approve(2_000_001)
    assert result.approved_by == REJECTED
    assert result.path == ("TeamLead", "Manager", "Director")
    assert not result.approved


def test_negative_amount_is_an_error() -> None:
    with pytest.raises(InvalidAmountError):
        default_chain().approve(-1)
    with pytest.raises(ValueError):  # InvalidAmountError is a ValueError
        Director().approve(-500)


def test_walk_can_start_in_the_middle_of_the_chain() -> None:
    head = TeamLead()
    manager = head.set_next(Manager())
    manager.set_next(Director())
    assert manager.approve(50).path == ("Manager",)


def test_single_handler_without_successor_rejects_above_its_limit() -> None:
    result = TeamLead().approve(100_001)
    assert result.approved_by == REJECTED
    assert result.path == ("TeamLead",)


def test_set_next_returns_the_successor_for_fluent_building() -> None:
    head = TeamLead()
    director = Director()
    assert head.set_next(Manager()).set_next(director) is director


def test_a_handler_can_override_its_rule_without_touching_the_others() -> None:
    class FrozenManager(Manager):
        """A manager whose approvals are frozen: always passes the claim on."""

        def can_approve(self, amount_cents: int) -> bool:
            return False

    head = TeamLead()
    head.set_next(FrozenManager()).set_next(Director())
    assert head.approve(200_000).approved_by == "Director"
