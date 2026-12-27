"""Example 9: cross-shard transactions, avoided first, then done with a saga.

**Avoid them.** Pick a shard key that puts the rows one request changes
together on one shard. With hash tags (``"{acme}:invoice-7"`` and
``"{acme}:balance"`` share the slot of ``acme``) a transfer inside a tenant is
a local, fully atomic :meth:`QueryRouter.transact`.

**When you cannot**, for example moving credit between two users on
different shards, a two-phase commit would hold locks on both shards across a
network round trip and block if the coordinator dies. A **saga** runs one
local transaction per shard and, if a later step fails, runs *compensating*
transactions for the earlier ones:

1. debit the source account (fails cleanly if the balance is too low);
2. credit the destination account;
3. if step 2 fails for good: refund the source (the compensation).

What makes it safe:

* every step has an ``op_id`` derived from the saga id, so a retried or
  duplicated step is applied once (the shard remembers op ids, and hands them
  over when the account's slot moves);
* the coordinator writes its progress to a log, so a crashed coordinator is
  resumed from the last logged state, and a step that already happened is a
  no-op. A saga that had begun to refund only ever finishes the refund: trying
  the credit again could pay the same money out twice;
* after a crash the coordinator cannot know whether the credit was sent. If
  the destination does not answer then, the saga stays open and is resumed
  later. A refund would be a guess;
* one coordinator at a time works on a saga, and a saga id belongs to one
  source, destination and amount.

Two limits of this lesson. The log is a dict in memory; in real life it is a
table on a shard, and "one coordinator at a time" is a lease in that table.
And a failed call here always means "nothing was written". Over a real network
a timeout says nothing, so a first credit that times out has to be asked again
with the same op id, never refunded at once.

What it gives up: **isolation**. Between the debit and the credit the money
is in neither account, and a reader summing balances sees less than the
total (``test_saga_is_not_isolated_readers_see_money_in_flight``). Systems
that need isolation as well keep such transfers on one shard, or use a
database with distributed transactions (Spanner, CockroachDB) and pay the
latency.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections.abc import Iterator
from contextlib import contextmanager
from dataclasses import dataclass, field

from sharding.metrics import log_event
from sharding.query_router import QueryRouter, RequestFailed


class InsufficientFunds(Exception):
    """The debit step found too little money; the saga aborts with nothing to undo."""


class AccountMissing(Exception):
    """The credit step found no destination account."""


class SagaConflict(Exception):
    """The saga id is in use: another coordinator is running it, or it was started with other values."""


class CoordinatorCrash(Exception):
    """Injected failure: the saga coordinator dies between two steps."""


@dataclass
class SagaLog:
    """The coordinator's log (a dict here, a durable table on a shard in real life)."""

    entries: dict[str, dict[str, object]] = field(default_factory=dict)
    _running: set[str] = field(default_factory=set, repr=False)
    _lock: threading.Lock = field(default_factory=threading.Lock, repr=False)

    @contextmanager
    def owned(self, saga_id: str) -> Iterator[None]:
        """Work on ``saga_id`` alone; :class:`SagaConflict` if somebody else is at it."""
        with self._lock:
            if saga_id in self._running:
                raise SagaConflict(f"saga {saga_id!r} is being run by another coordinator")
            self._running.add(saga_id)
        try:
            yield
        finally:
            with self._lock:
                self._running.remove(saga_id)

    def write(self, saga_id: str, **fields: object) -> None:
        """Record progress for ``saga_id``."""
        self.entries.setdefault(saga_id, {}).update(fields)

    def state(self, saga_id: str) -> str | None:
        """Last recorded state."""
        entry = self.entries.get(saga_id)
        return None if entry is None else str(entry["state"])


def _check_amount(amount: int) -> None:
    if not isinstance(amount, int) or amount <= 0:
        raise ValueError("amount must be a positive whole number")


def _debit(amount: int):
    def fn(balance):
        if balance is None or balance < amount:
            raise InsufficientFunds(f"balance {balance} < {amount}")
        return balance - amount
    return fn


def _credit(amount: int):
    def fn(balance):
        if balance is None:
            raise AccountMissing("no such account")
        return balance + amount
    return fn


class TransferSaga:
    """Moves ``amount`` between two accounts that may live on different shards."""

    def __init__(self, router: QueryRouter, log: SagaLog | None = None, crash_after: str | None = None) -> None:
        """``crash_after`` injects a coordinator crash.

        ``"debit"``: after the debit is done and logged. ``"credit"`` or
        ``"refund"``: after the shard did the step but before it is logged.
        """
        self.router = router
        self.log = log or SagaLog()
        self.crash_after = crash_after

    def transfer(self, saga_id: str, source: str, destination: str, amount: int) -> str:
        """Run (or resume) the saga. Returns ``committed``, ``compensated`` or ``aborted``."""
        _check_amount(amount)
        terms = {"source": source, "destination": destination, "amount": amount}
        with self.log.owned(saga_id):
            entry = self.log.entries.get(saga_id)
            if entry is None:
                self.log.write(saga_id, state="started", **terms)
            elif {name: entry[name] for name in terms} != terms:
                raise SagaConflict(f"saga {saga_id!r} was started with other values")
            return self._run(saga_id, source, destination, amount, resumed=entry is not None)

    def _run(self, saga_id: str, source: str, destination: str, amount: int, resumed: bool) -> str:
        state = self.log.state(saga_id)
        if state in ("committed", "compensated", "aborted"):
            return state  # a duplicate request: answer from the log
        if state == "compensating":
            return self._refund(saga_id, source, amount)
        if state == "started":
            try:
                self._step(saga_id, "debit", source, _debit(amount), amount)
            except InsufficientFunds:
                self.log.write(saga_id, state="aborted")
                return "aborted"
            self.log.write(saga_id, state="debited")
            if self.crash_after == "debit":
                raise CoordinatorCrash(saga_id)
        try:
            self._step(saga_id, "credit", destination, _credit(amount), amount)
        except (AccountMissing, RequestFailed) as err:
            if resumed and isinstance(err, RequestFailed):
                raise  # the credit may have happened before the crash: resume again later
            log_event("saga_compensate", saga_id, reason=type(err).__name__, source=source, amount=amount)
            self.log.write(saga_id, state="compensating")
            return self._refund(saga_id, source, amount)
        self.log.write(saga_id, state="committed")
        return "committed"

    def _refund(self, saga_id: str, source: str, amount: int) -> str:
        self._step(saga_id, "refund", source, _credit(amount), amount)
        self.log.write(saga_id, state="compensated")
        return "compensated"

    def _step(self, saga_id: str, step: str, account: str, fn, amount: int) -> None:
        self.router.mutate(account, fn, op_id=f"{saga_id}:{step}", request_id=saga_id, fingerprint=f"{step}:{amount}")
        if self.crash_after == step != "debit":
            raise CoordinatorCrash(saga_id)

    def resume(self, saga_id: str) -> str:
        """Finish a saga a crashed coordinator left behind, from its last logged state.

        Raises :class:`RequestFailed` while the shard it needs does not answer; call it again later.
        """
        entry = self.log.entries[saga_id]
        return self.transfer(saga_id, str(entry["source"]), str(entry["destination"]), int(entry["amount"]))


def local_transfer(router: QueryRouter, source: str, destination: str, amount: int, op_id: str) -> dict:
    """An atomic transfer between two keys on the same shard (co-located by a hash tag)."""
    _check_amount(amount)
    if source == destination:
        raise ValueError("source and destination are the same account")

    def fn(balances: dict) -> dict:
        if balances[source] is None or balances[source] < amount:
            raise InsufficientFunds(f"balance {balances[source]} < {amount}")
        return {source: balances[source] - amount, destination: (balances[destination] or 0) + amount}

    return router.transact([source, destination], fn, op_id=op_id, fingerprint=f"transfer:{amount}")
