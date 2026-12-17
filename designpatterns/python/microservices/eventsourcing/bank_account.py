"""Event Sourcing: store what happened, derive the current state.

A bank account is never saved as ``{"balance": 3800}``. Only its events are
saved, in an append-only :class:`EventStore` with one *stream* per account:
``AccountOpened``, ``MoneyDeposited``, ``MoneyWithdrawn``, ``AccountClosed``.
The balance is whatever replaying those events gives (:meth:`BankAccount.replay`).

Every append says which stream version the writer based its decision on. If
someone else appended in the meantime the versions differ and the append fails
(:class:`ConcurrencyConflictError`): optimistic concurrency without locks. The
loser reloads, decides again and retries.

This is the compact pattern lesson. ``system-design/event-sourcing-cqrs`` in
this repository goes further (snapshots, projections, upcasting).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass


class ConcurrencyConflictError(Exception):
    """An append's expected version did not match the stream's current version."""

    def __init__(self, stream_id: str, expected: int, actual: int) -> None:
        """Record which stream conflicted and the two versions."""
        super().__init__(f"stream {stream_id}: expected version {expected}, actual {actual}")
        self.stream_id = stream_id
        self.expected = expected
        self.actual = actual


class AccountError(Exception):
    """A command broke a business rule (unknown or closed account, overdraft, ...)."""


@dataclass(frozen=True)
class AccountOpened:
    """The account exists from now on."""

    owner: str


@dataclass(frozen=True)
class MoneyDeposited:
    """Money came in."""

    amount_cents: int


@dataclass(frozen=True)
class MoneyWithdrawn:
    """Money went out."""

    amount_cents: int


@dataclass(frozen=True)
class AccountClosed:
    """No more commands are accepted."""


#: Any account event.
AccountEvent = AccountOpened | MoneyDeposited | MoneyWithdrawn | AccountClosed


@dataclass(frozen=True)
class RecordedEvent:
    """An event as stored: which stream, its version there and its global position."""

    stream_id: str
    version: int
    position: int
    event: object

    @property
    def type(self) -> str:
        """The event's type name, e.g. ``"MoneyDeposited"``."""
        return type(self.event).__name__


class EventStore:
    """Append-only storage for event streams with per-stream versions."""

    def __init__(self) -> None:
        """Start with no streams."""
        self._streams: dict[str, list[RecordedEvent]] = {}
        self._all: list[RecordedEvent] = []  # every event in append order (global positions)

    def version(self, stream_id: str) -> int:
        """Number of events in the stream; 0 if it does not exist."""
        return len(self._streams.get(stream_id, ()))

    def append(self, stream_id: str, expected_version: int, events: Sequence[object]) -> int:
        """Append ``events`` if the stream is still at ``expected_version``; return the new version.

        All events are written or none: the check happens before anything is added.

        Raises:
            ValueError: if ``events`` is empty.
            ConcurrencyConflictError: if the stream moved on since the caller read it.
        """
        if not events:
            raise ValueError("nothing to append")
        actual = self.version(stream_id)
        if actual != expected_version:
            raise ConcurrencyConflictError(stream_id, expected_version, actual)
        stream = self._streams.setdefault(stream_id, [])
        for event in events:
            recorded = RecordedEvent(stream_id, len(stream) + 1, len(self._all) + 1, event)
            stream.append(recorded)
            self._all.append(recorded)
        return len(stream)

    def read_stream(self, stream_id: str) -> list[RecordedEvent]:
        """The stream's events, oldest first (empty for an unknown stream)."""
        return list(self._streams.get(stream_id, ()))

    def read_all(self, after_position: int = 0) -> list[RecordedEvent]:
        """Events of every stream with a global position greater than ``after_position``."""
        return list(self._all[max(after_position, 0):])


@dataclass(frozen=True)
class BankAccount:
    """Current state of an account, derived from its events. Never stored."""

    account_id: str
    owner: str = ""
    balance_cents: int = 0
    is_open: bool = False
    version: int = 0

    @classmethod
    def replay(cls, account_id: str, recorded: Sequence[RecordedEvent]) -> BankAccount:
        """Rebuild the state by applying ``recorded`` in order."""
        account = cls(account_id)
        for r in recorded:
            account = account._apply(r.event, r.version)
        return account

    def _apply(self, event: object, version: int) -> BankAccount:
        # Applying an event never validates: the event already happened.
        match event:
            case AccountOpened(owner=owner):
                return BankAccount(self.account_id, owner, 0, True, version)
            case MoneyDeposited(amount_cents=amount):
                return BankAccount(self.account_id, self.owner, self.balance_cents + amount, self.is_open, version)
            case MoneyWithdrawn(amount_cents=amount):
                return BankAccount(self.account_id, self.owner, self.balance_cents - amount, self.is_open, version)
            case AccountClosed():
                return BankAccount(self.account_id, self.owner, self.balance_cents, False, version)
        raise TypeError(f"unknown event {event!r}")

    # Decisions: check the rules against the current state and return the
    # events that should happen. They change nothing; the service appends.
    def deposit(self, amount_cents: int) -> list[AccountEvent]:
        """Events for a deposit.

        Raises:
            AccountError: if the account is unknown or closed, or the amount is not positive.
        """
        self._require_open()
        self._require_positive(amount_cents)
        return [MoneyDeposited(amount_cents)]

    def withdraw(self, amount_cents: int) -> list[AccountEvent]:
        """Events for a withdrawal; withdrawing the whole balance is allowed.

        Raises:
            AccountError: if the account is unknown or closed, the amount is not positive
                or larger than the balance (no overdraft).
        """
        self._require_open()
        self._require_positive(amount_cents)
        if amount_cents > self.balance_cents:
            raise AccountError(f"insufficient funds: balance {self.balance_cents}, requested {amount_cents}")
        return [MoneyWithdrawn(amount_cents)]

    def close(self) -> list[AccountEvent]:
        """Events for closing the account.

        Raises:
            AccountError: if the account is unknown or closed, or the balance is not zero.
        """
        self._require_open()
        if self.balance_cents != 0:
            raise AccountError("withdraw the balance before closing")
        return [AccountClosed()]

    def _require_open(self) -> None:
        if self.version == 0:
            raise AccountError(f"unknown account {self.account_id}")
        if not self.is_open:
            raise AccountError(f"account {self.account_id} is closed")

    @staticmethod
    def _require_positive(amount_cents: int) -> None:
        if amount_cents <= 0:
            raise AccountError("amount must be positive")


class AccountService:
    """Load, decide, append: the application service around :class:`BankAccount`."""

    def __init__(self, store: EventStore) -> None:
        """Keep accounts in ``store`` (one stream per account id)."""
        self._store = store

    def load(self, account_id: str) -> BankAccount:
        """Replay the account's stream (an unknown account has version 0)."""
        return BankAccount.replay(account_id, self._store.read_stream(account_id))

    def open_account(self, account_id: str, owner: str) -> int:
        """Start a new stream; return its version (1).

        Raises:
            AccountError: if the stream already has events (open or closed).
        """
        if self._store.version(account_id) != 0:
            raise AccountError(f"account {account_id} already exists")
        return self._store.append(account_id, 0, [AccountOpened(owner)])

    def deposit(self, account_id: str, amount_cents: int) -> int:
        """Deposit and return the new version. See :meth:`BankAccount.deposit`."""
        account = self.load(account_id)
        return self._store.append(account_id, account.version, account.deposit(amount_cents))

    def withdraw(self, account_id: str, amount_cents: int) -> int:
        """Withdraw and return the new version. See :meth:`BankAccount.withdraw`."""
        account = self.load(account_id)
        # Appending with the version we decided on: if another writer got in
        # first, the balance we checked may be stale, so the append must fail.
        return self._store.append(account_id, account.version, account.withdraw(amount_cents))

    def close_account(self, account_id: str) -> int:
        """Close and return the new version. See :meth:`BankAccount.close`."""
        account = self.load(account_id)
        return self._store.append(account_id, account.version, account.close())

    def balance(self, account_id: str) -> int:
        """Balance after replaying every event.

        Raises:
            AccountError: if the account does not exist.
        """
        account = self.load(account_id)
        if account.version == 0:
            raise AccountError(f"unknown account {account_id}")
        return account.balance_cents

    def history(self, account_id: str) -> list[str]:
        """Event type names of the stream, oldest first (``[]`` if unknown)."""
        return [r.type for r in self._store.read_stream(account_id)]


def main() -> None:
    """Demo: an account whose state is replayed from its events, plus business rules and a version conflict.

    Run from ``designpatterns/python``::

        python3 -m microservices.eventsourcing.bank_account
    """
    print("== Event Sourcing (bank account) ==")
    store = EventStore()
    accounts = AccountService(store)
    print(f"open_account('acc-1', 'ana') -> version {accounts.open_account('acc-1', 'ana')}")
    print(f"deposit 10000 -> version {accounts.deposit('acc-1', 10_000)}")
    print(f"withdraw 2500 -> version {accounts.withdraw('acc-1', 2_500)}")
    print(f"history -> {accounts.history('acc-1')}")
    # The balance is never stored: it is computed by replaying the events.
    account = BankAccount.replay("acc-1", store.read_stream("acc-1"))
    print(f"replay -> owner {account.owner}, balance {account.balance_cents}, open {account.is_open}, "
          f"version {account.version}")
    try:
        accounts.withdraw("acc-1", 99_999)
    except AccountError as exc:
        print(f"withdraw 99999 -> error: {exc}")
    # Two writers both read version 3; the second append must not silently win.
    stale = accounts.load("acc-1")
    accounts.deposit("acc-1", 100)
    try:
        store.append("acc-1", stale.version, stale.deposit(500))
    except ConcurrencyConflictError as exc:
        print(f"append with a stale version -> error: {exc}")
    accounts.withdraw("acc-1", accounts.balance("acc-1"))
    print(f"withdraw the whole balance (edge case) -> balance {accounts.balance('acc-1')}")
    accounts.close_account("acc-1")
    try:
        accounts.deposit("acc-1", 100)
    except AccountError as exc:
        print(f"deposit after close -> error: {exc}")
    print(f"read_all() -> {[(r.position, r.type) for r in store.read_all()]}")


if __name__ == "__main__":
    main()
