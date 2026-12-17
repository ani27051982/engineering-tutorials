"""Where the key lives: with the account, or on its own shard.

Three ways to place the idempotency key relative to the account it protects,
each run with a crash at every point between its transactions, then a retry
that takes the key over after the lease and resumes from the recorded
recovery point:

* ``colocated``: key and account on the same shard. Claim, then one local
  transaction that debits, inserts the transfer *and* moves the recovery
  point. A crash can only fall between whole commits, so the recovery
  point always tells the truth. One debit, whatever happens.
* ``separate_naive``: keys sharded by their own hash, on another database.
  The debit commits on the account shard, the recovery point on the key
  shard, in two transactions. A crash between them leaves the account
  debited while the key still says ``started``; the retry debits again.
* ``separate_two_phase``: the key shard records the *intent* first (the
  transfer id is chosen and stored with the claim), then the account shard
  applies it with a uniqueness check on that transfer id (insert the
  transfer row and debit only if the id is new). Re-applying is a no-op, so
  the crash costs nothing. One extra round trip, and the account shard must
  keep the transfer ids (a natural idempotency key) for as long as the key.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass

from idempotency.storage import Shard

STRATEGIES = ("colocated", "separate_naive", "separate_two_phase")
CRASH_POINTS = ("none", "after_claim", "after_debit", "after_mark")


@dataclass(frozen=True)
class _Row:
    client_id: str
    value: object


class _Crashed(Exception):
    pass


def _put(shard: Shard, table: str, ident, value) -> None:
    with shard.transaction() as tx:
        tx.put(table, ident, _Row("c1", value))


def _get(shard: Shard, table: str, ident):
    row = shard.get(table, ident)
    return None if row is None else row.value


def run(strategy: str, crash_at: str, amount: int = 100) -> dict:
    """One transfer of ``amount`` with a crash at ``crash_at``, then the retry; returns the damage."""
    if strategy not in STRATEGIES or crash_at not in CRASH_POINTS:
        raise ValueError((strategy, crash_at))
    account_shard = Shard(0)
    key_shard = account_shard if strategy == "colocated" else Shard(1)
    _put(account_shard, "accounts", "acc", 1_000)
    transactions = {"count": 0, "shards": set()}
    ids = iter(range(1, 100))

    def tx(shard: Shard, writes: list[tuple[str, object, object]], guard=None) -> bool:
        with shard.transaction() as t:
            if guard is not None and not guard(t):
                return False
            for table, ident, value in writes:
                t.put(table, ident, _Row("c1", value))
        transactions["count"] += 1
        transactions["shards"].add(shard.shard_id)
        return True

    def attempt(crash: str) -> None:
        point = _get(key_shard, "keys", "k")
        if point is None:
            transfer_id = f"tr_{next(ids)}"
            # Claim. The two-phase variant stores the transfer id it will use with the claim.
            tx(key_shard, [("keys", "k", ("started", transfer_id))])
            point = ("started", transfer_id)
            if crash == "after_claim":
                raise _Crashed
        state, transfer_id = point
        if state == "started":
            balance = _get(account_shard, "accounts", "acc")
            if strategy == "colocated":
                tx(account_shard, [("accounts", "acc", balance - amount), ("transfers", transfer_id, amount),
                                   ("keys", "k", ("applied", transfer_id))])
            elif strategy == "separate_naive":
                fresh = f"tr_{next(ids)}"  # the naive flow makes a new transfer row on every attempt
                tx(account_shard, [("accounts", "acc", balance - amount), ("transfers", fresh, amount)])
            else:
                tx(account_shard, [("accounts", "acc", balance - amount), ("transfers", transfer_id, amount)],
                   guard=lambda t: t.get("transfers", transfer_id) is None)
            if crash == "after_debit":
                raise _Crashed
            if strategy != "colocated":
                tx(key_shard, [("keys", "k", ("applied", transfer_id))])
            if crash == "after_mark":
                raise _Crashed
        tx(key_shard, [("keys", "k", ("finished", transfer_id))])

    crashed = False
    try:
        attempt(crash_at)
    except _Crashed:
        crashed = True
        attempt("none")  # the retry (or the recovery worker) after the lease expired
    debits = (1_000 - _get(account_shard, "accounts", "acc")) // amount
    return {
        "strategy": strategy,
        "crash_at": crash_at,
        "crashed": crashed,
        "debits": debits,
        "transfer_rows": len(account_shard.rows("transfers")),
        "transactions": transactions["count"],
        "shards_touched": len(transactions["shards"]),
    }


def compare() -> list[dict]:
    """Every strategy against every crash point."""
    return [run(s, c) for s in STRATEGIES for c in CRASH_POINTS]
