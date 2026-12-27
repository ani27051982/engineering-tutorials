"""Entities and value objects of the bank domain. Plain dataclasses, no I/O.

* :class:`Account` holds a balance in minor units (cents) and a **version**
  that goes up by one on every change. The version is what optimistic
  concurrency checks: a repository saves an account only if the stored
  version is still the one this unit of work read.
* :class:`Entry` is one line of the ledger: every balance change produces
  exactly one entry, numbered by the account version it created, so the
  ledger of an account is ``1, 2, 3...`` with no gaps and no duplicates.
* :class:`Payout` is money leaving the bank through the payment port.
* :class:`CommandRecord` is the stored result of an idempotent command.
* :class:`Event` sits in the outbox until a notification has been sent.
* :class:`Outcome` is what a use case returns to a driving adapter.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

from bank.domain.errors import InsufficientFunds, InvalidCommand

#: Minor units per major unit; the anti-corruption layer needs this to talk to the legacy API.
CURRENCY_EXPONENT = {"USD": 2, "EUR": 2, "GBP": 2, "INR": 2, "JPY": 0}

#: Largest amount of one command, and largest balance a deposit or transfer may leave (minor units: 10^13
#: dollars). Far below 2^63, where sqlite's INTEGER ends and the in-memory adapter would just go on.
MAX_AMOUNT = 10**15

PENDING = "pending"
SUCCEEDED = "succeeded"
FAILED = "failed"


@dataclass(frozen=True)
class Entry:
    """One ledger line: ``amount`` is signed (negative for a debit)."""

    account_id: str
    n: int
    ref: str
    amount: int
    balance_after: int
    at_ms: int


@dataclass
class Account:
    """A bank account. Mutate it only through :meth:`apply`, which also writes the ledger line."""

    id: str
    owner: str
    currency: str
    balance: int = 0
    version: int = 0

    def apply(self, amount: int, ref: str, at_ms: float) -> Entry:
        """Change the balance by ``amount`` (negative = debit); refuse to go below zero."""
        if amount < 0 and self.balance + amount < 0:
            raise InsufficientFunds(f"{self.id} has {self.balance}, needs {-amount}")
        self.balance += amount
        self.version += 1
        return Entry(self.id, self.version, ref, amount, self.balance, int(at_ms))

    def view(self) -> dict[str, Any]:
        """The account as a driving adapter shows it."""
        return {"id": self.id, "owner": self.owner, "currency": self.currency, "balance": self.balance,
                "version": self.version}


@dataclass
class Payout:
    """Money sent out through the payment port. ``status`` is pending, succeeded or failed.

    While it is pending, ``updated_ms`` is when the last call of the payment port was claimed: until the claim
    runs out nobody else may call the port for this payout. ``attempts`` counts those claims.
    """

    id: str
    account_id: str
    beneficiary: str
    amount: int
    currency: str
    status: str = PENDING
    external_ref: str | None = None
    reason: str | None = None
    attempts: int = 0
    updated_ms: int = 0
    key: str = ""
    version: int = 0

    def view(self) -> dict[str, Any]:
        """The payout as a driving adapter shows it."""
        return {"id": self.id, "account": self.account_id, "beneficiary": self.beneficiary, "amount": self.amount,
                "currency": self.currency, "status": self.status, "external_ref": self.external_ref,
                "reason": self.reason}


@dataclass
class CommandRecord:
    """The stored result of one idempotent command, scoped to an account (``scope``) and a key."""

    scope: str
    key: str
    fingerprint: str
    status: str
    code: str | None
    body: dict[str, Any]
    version: int = 0


@dataclass(frozen=True)
class Event:
    """A domain event in the outbox. It is committed in the same unit of work as the change it reports."""

    id: str
    account_id: str
    type: str
    payload: dict[str, Any] = field(default_factory=dict)
    created_ms: int = 0


@dataclass(frozen=True)
class Notification:
    """What the notification port sends; ``id`` is the event id, so a resend can be deduplicated."""

    id: str
    recipient: str
    kind: str
    text: str


@dataclass(frozen=True)
class PayoutRequest:
    """What the core asks the payment port to do. ``resumed`` means an earlier try may have reached it.

    ``claim_ends_ms``: from then on somebody else may resume this payout, so an adapter must not start a
    payment that could still be under way at that time.
    """

    payout_id: str
    beneficiary: str
    amount: int
    currency: str
    resumed: bool = False
    claim_ends_ms: float | None = None


@dataclass(frozen=True)
class PayoutReceipt:
    """A definitive yes from the payment port."""

    payout_id: str
    external_ref: str


@dataclass(frozen=True)
class Outcome:
    """What a use case returns: ``kind`` is completed, rejected or pending.

    ``body`` is the answer a driving adapter shows; ``replayed`` says it came
    from a stored command record; ``attempts`` counts optimistic retries.
    """

    kind: str
    code: str | None
    body: dict[str, Any]
    replayed: bool = False
    attempts: int = 1


def validate_amount(amount: Any) -> int:
    """A positive whole number of minor units (``True`` is not a number here)."""
    if not isinstance(amount, int) or isinstance(amount, bool) or amount <= 0:
        raise InvalidCommand("amount must be a positive integer of minor units")
    if amount > MAX_AMOUNT:
        raise InvalidCommand(f"amount must be at most {MAX_AMOUNT}")
    return amount


def validate_currency(currency: Any) -> str:
    """One of the currencies the bank knows."""
    if not isinstance(currency, str) or currency not in CURRENCY_EXPONENT:
        raise InvalidCommand(f"unknown currency {currency!r}")
    return currency
