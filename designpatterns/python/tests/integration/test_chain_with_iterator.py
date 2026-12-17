"""Integration: the approval chain walked with the Iterator pattern's iterators.

The chain only exposes ``next_handler()``. Collecting the handlers into a list
lets a ``ForwardIterator`` and a ``FilterIterator`` walk them, and the first
handler the filter yields must be exactly the one the chain itself picks.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.chainofresponsibility import REJECTED, Approver, default_chain
from behavioral.iterator import FilterIterator, ForwardIterator

pytestmark = pytest.mark.integration


def handlers_of(head: Approver) -> list[Approver]:
    out: list[Approver] = []
    handler: Approver | None = head
    while handler is not None:
        out.append(handler)
        handler = handler.next_handler()
    return out


@pytest.mark.parametrize("amount", [0, 99_999, 100_000, 100_001, 499_999, 500_001, 2_000_000, 2_000_001])
def test_filter_iterator_finds_the_same_approver_as_the_chain(amount: int) -> None:
    head = default_chain()
    capable = FilterIterator(ForwardIterator(handlers_of(head)), lambda h: h.can_approve(amount))
    expected = capable.next().name if capable.has_next() else REJECTED
    assert head.approve(amount).approved_by == expected


def test_forward_iterator_reproduces_the_path_the_chain_walked() -> None:
    head = default_chain()
    amount = 300_000
    walked = []
    it = ForwardIterator(handlers_of(head))
    while it.has_next():
        handler = it.next()
        walked.append(handler.name)
        if handler.can_approve(amount):
            break
    assert tuple(walked) == head.approve(amount).path


def test_audit_report_lists_who_may_sign_a_batch_of_claims() -> None:
    """A realistic use: for each claim, every handler allowed to sign it, cheapest first."""
    head = default_chain()
    claims = ForwardIterator([50_000, 750_000, 3_000_000])
    report = {}
    while claims.has_next():
        amount = claims.next()
        signers = FilterIterator(ForwardIterator(handlers_of(head)), lambda h, a=amount: h.can_approve(a))
        report[amount] = [h.name for h in signers]
    assert report == {
        50_000: ["TeamLead", "Manager", "Director"],
        750_000: ["Director"],
        3_000_000: [],
    }
