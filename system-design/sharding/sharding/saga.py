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
  duplicated step is applied once (the shard remembers op ids);
* the coordinator writes its progress to a durable log before each step, so a
  crashed coordinator is resumed by re-running from the log, and steps that
  already happened are no-ops.

What it gives up: **isolation**. Between the debit and the credit the money
is in neither account, and a reader summing balances sees less than the
total (``test_saga_is_not_isolated_readers_see_money_in_flight``). Systems
that need isolation as well keep such transfers on one shard, or use a
database with distributed transactions (Spanner, CockroachDB) and pay the
latency.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass, field

from sharding.metrics import log_event
from sharding.query_router import QueryRouter, RequestFailed


class InsufficientFunds(Exception):
    """The debit step found too little money; the saga aborts with nothing to undo."""


class AccountMissing(Exception):
    """The credit step found no destination account."""


class CoordinatorCrash(Exception):
    """Injected failure: the saga coordinator dies between two steps."""


@dataclass
class SagaLog:
    """The coordinator's durable log (a table on a shard in real life)."""

    entries: dict[str, dict[str, object]] = field(default_factory=dict)

    def write(self, saga_id: str, **fields: object) -> None:
        """Record progress for ``saga_id``."""
        self.entries.setdefault(saga_id, {}).update(fields)

    def state(self, saga_id: str) -> str | None:
        """Last recorded state."""
        entry = self.entries.get(saga_id)
        return None if entry is None else str(entry["state"])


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
        """``crash_after`` ("debit") injects a coordinator crash after that step."""
        self.router = router
        self.log = log or SagaLog()
        self.crash_after = crash_after

    def transfer(self, saga_id: str, source: str, destination: str, amount: int) -> str:
        """Run (or resume) the saga. Returns ``committed``, ``compensated`` or ``aborted``."""
        if amount <= 0:
            raise ValueError("amount must be positive")
        entry = self.log.entries.get(saga_id)
        if entry is not None and entry["state"] in ("committed", "compensated", "aborted"):
            return str(entry["state"])  # a duplicate request: answer from the log
        self.log.write(saga_id, state="started", source=source, destination=destination, amount=amount)
        try:
            self.router.mutate(source, _debit(amount), op_id=f"{saga_id}:debit", request_id=saga_id)
        except InsufficientFunds:
            self.log.write(saga_id, state="aborted")
            return "aborted"
        self.log.write(saga_id, state="debited")
        if self.crash_after == "debit":
            raise CoordinatorCrash(saga_id)
        try:
            self.router.mutate(destination, _credit(amount), op_id=f"{saga_id}:credit", request_id=saga_id)
        except (AccountMissing, RequestFailed) as err:
            log_event("saga_compensate", saga_id, reason=type(err).__name__, source=source, amount=amount)
            self.log.write(saga_id, state="compensating")
            self.router.mutate(source, _credit(amount), op_id=f"{saga_id}:refund", request_id=saga_id)
            self.log.write(saga_id, state="compensated")
            return "compensated"
        self.log.write(saga_id, state="committed")
        return "committed"

    def resume(self, saga_id: str) -> str:
        """Finish a saga a crashed coordinator left behind (re-runs it; done steps are no-ops)."""
        entry = self.log.entries[saga_id]
        return self.transfer(saga_id, str(entry["source"]), str(entry["destination"]), int(entry["amount"]))


def local_transfer(router: QueryRouter, source: str, destination: str, amount: int, op_id: str) -> dict:
    """An atomic transfer between two keys on the same shard (co-located by a hash tag)."""

    def fn(balances: dict) -> dict:
        if balances[source] is None or balances[source] < amount:
            raise InsufficientFunds(f"balance {balances[source]} < {amount}")
        return {source: balances[source] - amount, destination: (balances[destination] or 0) + amount}

    return router.transact([source, destination], fn, op_id=op_id)
