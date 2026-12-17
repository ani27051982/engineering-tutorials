"""Chain of Responsibility: an expense claim walks a chain of approvers.

* ``Approver`` is the *handler*: it either approves a claim or passes it to
  its successor. It only knows its own successor, never the whole chain.
* ``TeamLead``, ``Manager`` and ``Director`` are *concrete handlers*; they
  differ only in name and limit.
* The client calls ``approve`` on the head of the chain and gets an
  ``ApprovalResult`` saying who approved and which handlers were asked.

Behaviour matches ``fixtures/regression/chainofresponsibility.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass

#: ``ApprovalResult.approved_by`` when nobody in the chain could approve.
REJECTED = "rejected"


class InvalidAmountError(ValueError):
    """Raised for a negative expense amount."""


@dataclass(frozen=True)
class ApprovalResult:
    """Outcome of one claim: who approved it (or ``REJECTED``) and the path walked."""

    approved_by: str
    path: tuple[str, ...]

    @property
    def approved(self) -> bool:
        """Return whether some handler approved the claim."""
        return self.approved_by != REJECTED


class Approver:
    """Base handler. Subclasses set ``name`` and ``limit_cents``.

    A handler approves amounts up to and including its limit. Anything above
    goes to the successor; the last handler without a successor rejects.
    """

    name = "Approver"
    limit_cents = 0

    def __init__(self) -> None:
        """Create a handler with no successor."""
        self._next: Approver | None = None

    def set_next(self, handler: Approver) -> Approver:
        """Link ``handler`` after this one and return it, so links can be chained.

        ``team_lead.set_next(manager).set_next(director)`` builds
        TeamLead -> Manager -> Director.
        """
        self._next = handler
        return handler

    def next_handler(self) -> Approver | None:
        """Return the successor, or ``None`` at the end of the chain."""
        return self._next

    def can_approve(self, amount_cents: int) -> bool:
        """Return whether this handler may approve ``amount_cents`` (limit is inclusive).

        Override to change the rule for one handler without touching the others.
        """
        return amount_cents <= self.limit_cents

    def approve(self, amount_cents: int) -> ApprovalResult:
        """Start the walk at this handler.

        Raises:
            InvalidAmountError: if ``amount_cents`` is negative. Checked once,
                here, so no handler ever sees an invalid claim.
        """
        if amount_cents < 0:
            raise InvalidAmountError(f"amount must not be negative: {amount_cents}")
        path: list[str] = []
        return self._handle(amount_cents, path)

    def _handle(self, amount_cents: int, path: list[str]) -> ApprovalResult:
        # Each handler records itself before deciding, so a rejected claim
        # still shows everyone who looked at it.
        path.append(self.name)
        if self.can_approve(amount_cents):
            return ApprovalResult(self.name, tuple(path))
        if self._next is None:
            return ApprovalResult(REJECTED, tuple(path))
        return self._next._handle(amount_cents, path)


class TeamLead(Approver):
    """Approves claims up to 1,000.00 (100000 cents)."""

    name = "TeamLead"
    limit_cents = 100_000


class Manager(Approver):
    """Approves claims up to 5,000.00 (500000 cents)."""

    name = "Manager"
    limit_cents = 500_000


class Director(Approver):
    """Approves claims up to 20,000.00 (2000000 cents)."""

    name = "Director"
    limit_cents = 2_000_000


def default_chain() -> Approver:
    """Build TeamLead -> Manager -> Director and return the head."""
    head = TeamLead()
    head.set_next(Manager()).set_next(Director())
    return head


def main() -> None:
    """Demo: claims of different sizes walk TeamLead -> Manager -> Director.

    Run from ``designpatterns/python``::

        python3 -m behavioral.chainofresponsibility.approval
    """
    print("== Chain of Responsibility (expense approval) ==")
    chain = default_chain()
    for amount in (50_000, 100_000, 100_001, 1_500_000, 2_500_000):
        result = chain.approve(amount)
        print(f"approve({amount} cents) -> {result.approved_by} via {' -> '.join(result.path)}")
    # The client can start anywhere: a chain that begins at Manager skips the team lead.
    manager = Manager()
    manager.set_next(Director())
    print(f"approve(50000) starting at Manager -> {manager.approve(50_000).approved_by}")
    print(f"approve(0) (edge case) -> {chain.approve(0).approved_by}")
    try:
        chain.approve(-1)
    except InvalidAmountError as exc:
        print(f"approve(-1) -> error: {exc}")


if __name__ == "__main__":
    main()
