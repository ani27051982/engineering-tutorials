"""Ports: the interfaces the core owns and the adapters implement.

A **driven port** is something the core calls out to (storage, payments,
notifications, time, ids). It is written here, in the core's own words, and
an adapter outside the core implements it. A **driving port** is the set of
use cases in :mod:`bank.domain.service`, called by the HTTP and CLI adapters.

Driven ports in this lesson:

* :class:`UnitOfWork` with four repositories (:class:`AccountRepository`,
  :class:`PayoutRepository`, :class:`CommandLog`, :class:`Outbox`): one
  transaction across all of them. Reads go to the store; writes are kept
  until :meth:`UnitOfWork.commit`, which applies all of them or none and
  checks every version it read (optimistic concurrency).
* :class:`PaymentGateway`: pay a beneficiary outside the bank. The adapter
  behind it is an anti-corruption layer around a legacy API.
* :class:`Notifier`: tell an account owner what happened.
* :class:`Clock` and :class:`IdGenerator`: the core never reads the time or
  invents an id on its own.

The contract every adapter must meet is not only these signatures: it is the
shared suite in ``tests/contract/``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Protocol

from bank.domain.model import (Account, CommandRecord, Entry, Event, Notification, Payout, PayoutReceipt,
                               PayoutRequest)


class AccountRepository(Protocol):
    """Accounts and their ledger lines, inside one unit of work."""

    def get(self, account_id: str) -> Account | None:
        """The account as committed (or as changed earlier in this unit of work); a copy."""
        ...

    def add(self, account: Account) -> None:
        """A new account; ``commit`` raises :class:`~bank.domain.errors.AccountExists` if the id is taken."""
        ...

    def save(self, account: Account) -> None:
        """Write a changed account; ``commit`` checks the version it was read at."""
        ...

    def append_entry(self, entry: Entry) -> None:
        """Add a ledger line."""
        ...

    def entries(self, account_id: str) -> list[Entry]:
        """The committed ledger of one account, oldest first."""
        ...


class PayoutRepository(Protocol):
    """Payouts, inside one unit of work."""

    def get(self, account_id: str, payout_id: str) -> Payout | None:
        """One payout (a copy)."""
        ...

    def add(self, payout: Payout) -> None:
        """A new payout."""
        ...

    def save(self, payout: Payout) -> None:
        """Write a changed payout; ``commit`` checks its version."""
        ...

    def pending(self, limit: int) -> list[Payout]:
        """Payouts still pending, oldest first, across the whole store."""
        ...


class CommandLog(Protocol):
    """Stored results of idempotent commands, keyed by (scope, key)."""

    def get(self, scope: str, key: str) -> CommandRecord | None:
        """The stored record, if any (a copy)."""
        ...

    def add(self, record: CommandRecord) -> None:
        """A first record; ``commit`` raises :class:`~bank.domain.errors.DuplicateCommand` if one exists."""
        ...

    def save(self, record: CommandRecord) -> None:
        """Replace a record read in this unit of work (pending to final); ``commit`` checks its version."""
        ...


class Outbox(Protocol):
    """Events written in the same transaction as the change, sent after commit."""

    def add(self, event: Event) -> None:
        """Queue an event."""
        ...

    def pending(self, limit: int) -> list[Event]:
        """Committed events not yet sent, oldest first."""
        ...

    def mark_sent(self, events: list[Event]) -> None:
        """Mark events as sent (idempotent)."""
        ...


class UnitOfWork(Protocol):
    """One transaction across the four repositories. Use as a context manager; leaving it without
    ``commit`` throws the buffered writes away."""

    accounts: AccountRepository
    payouts: PayoutRepository
    commands: CommandLog
    outbox: Outbox

    def __enter__(self) -> UnitOfWork:
        ...

    def __exit__(self, *exc: object) -> None:
        ...

    def commit(self) -> None:
        """Apply every buffered write or none. Raises ConcurrencyConflict, DuplicateCommand, AccountExists."""
        ...


#: A factory that opens a new unit of work (one per attempt of a command).
UnitOfWorkFactory = Callable[[], UnitOfWork]


class PaymentGateway(Protocol):
    """Pay a beneficiary outside the bank, at most once per ``payout_id``.

    The core helps: it never has two calls for one payout under way (see ``claim_ends_ms`` of the request).
    """

    def pay_out(self, request: PayoutRequest) -> PayoutReceipt:
        """A receipt, or :class:`~bank.domain.errors.PaymentDeclined` (definitive no), or
        :class:`~bank.domain.errors.PaymentUnavailable` (no definitive answer: try again later
        with ``resumed=True``)."""
        ...


class Notifier(Protocol):
    """Deliver a notification, at most once per ``notification.id``."""

    def send(self, notification: Notification) -> None:
        """Deliver, or raise :class:`~bank.domain.errors.NotifierUnavailable`."""
        ...


class Clock(Protocol):
    """The current time in milliseconds."""

    def now_ms(self) -> float:
        ...


class IdGenerator(Protocol):
    """New unique ids such as ``tr_000001``."""

    def next_id(self, prefix: str) -> str:
        ...
