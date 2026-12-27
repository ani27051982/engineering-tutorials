"""The six worked examples. Each returns plain data; ``tests/regression/golden/<name>.json`` pins it.

1. :func:`ports_and_adapters`: one batch script through the CLI adapter on five
   adapter sets chosen by config (memory, sqlite, 4 shards of each, other
   payment and notifier adapters); the same outcomes everywhere. Plus the
   import-boundary report of the core.
2. :func:`concurrency`: the lost update a last-writer-wins store allows and
   versions prevent; the cost of optimistic retries on one hot account;
   idempotent commands, including two concurrent duplicates.
3. :func:`transactions`: notify inside the transaction against the outbox;
   a notifier outage; a transfer across two shards with an all-or-nothing
   commit against a shard-by-shard commit.
4. :func:`anti_corruption`: what the anti-corruption layer translates; a
   timeout that hid a payment and the status query that finds it; the
   breaker during a 30-second hang of the legacy switch.
5. :func:`sharding`: routing by account id, adding a shard while idempotency
   keys keep working, a hot account moved to its own shard, memory and
   sqlite giving the same balances.
6. :func:`testing_pyramid`: what one scenario touches at each test layer.

Every example uses a fake clock and fixed seeds, so the output is the same
on every machine.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import random
import threading
from collections import Counter as Tally
from pathlib import Path
from typing import Any

from bank.adapters.cli import run_batch
from bank.adapters.http_api import make_server, serve_in_background
from bank.adapters.instrument import PortObserver, timed_port, timed_uow_factory
from bank.adapters.legacy_switch import LegacySwitch
from bank.adapters.memory import MemoryBackend, memory_store
from bank.adapters.notifiers import JsonlNotifier, RecordingNotifier
from bank.adapters.payments import CircuitBreaker, FakePaymentGateway, LegacyPaymentGateway
from bank.adapters.sharding import slot_of
from bank.adapters.sqlite_store import SqliteBackend, sqlite_store
from bank.adapters.store import Store
from bank.bootstrap import Config, build
from bank.boundary import check_package, imports_in_source, is_allowed
from bank.clock import FakeClock, SequentialIds
from bank.domain import (BankService, ConcurrencyConflict, IdempotencyKeyReused, Notification, OpenAccount,
                         RequestPayout, TransferMoney)
from bank.domain.model import PayoutRequest
from bank.domain.service import render
from bank.metrics import Registry

ROOT = Path(__file__).resolve().parent.parent


def _service(store: Store, payments: Any = None, notifier: Any = None, clock: Any = None,
             ids: Any = None, cls: type = BankService) -> BankService:
    """A core wired by hand (the examples that interleave threads need two services on one store)."""
    clock = clock or FakeClock(0)
    return cls(store, payments or FakePaymentGateway(), notifier or RecordingNotifier(), clock,
               ids or SequentialIds())


def _reset_statements(store: Store) -> None:
    """Count the SQL of the scenario, not the SQL that opens the store."""
    for b in store.backends:
        if hasattr(b, "statements"):
            b.statements = 0


def _total(store: Store) -> int:
    return sum(a.balance for a in store.all_accounts())


class Gate:
    """Forces an interleaving: every party's first commit waits until all parties have read,
    then the commits run in party order (0, 1, ...). Later attempts run freely."""

    def __init__(self, parties: int) -> None:
        self.barrier = threading.Barrier(parties)
        self.turns = [threading.Event() for _ in range(parties)]
        self.turns[0].set()
        self.used: set[int] = set()

    def factory(self, store: Store, party: int):
        def make():
            uow = store()
            inner = uow.commit

            def commit():
                if party in self.used:
                    return inner()
                self.used.add(party)
                self.barrier.wait(5)
                self.turns[party].wait(5)
                try:
                    return inner()
                finally:
                    if party + 1 < len(self.turns):
                        self.turns[party + 1].set()

            uow.commit = commit
            return uow

        return make


def _run_parties(calls: list) -> list:
    """Run each zero-argument call in its own thread; return results (or exceptions) in order."""
    out: list[Any] = [None] * len(calls)

    def run(i, fn):
        try:
            out[i] = fn()
        except Exception as err:  # noqa: BLE001 - reported as data
            out[i] = err

    threads = [threading.Thread(target=run, args=(i, fn)) for i, fn in enumerate(calls)]
    for t in threads:
        t.start()
    for t in threads:
        t.join(10)
    return out


# ---------------------------------------------------------------------------
# 1. ports and adapters
# ---------------------------------------------------------------------------
SCRIPT = [
    "open,alice,Alice,USD,10000",
    "open,bob,Bob,USD,500",
    "open,carol,Carol,EUR,0",
    "transfer,alice,bob,2500,USD,k1",
    "transfer,alice,bob,2500,USD,k1",
    "transfer,alice,bob,9999,USD,k1",
    "transfer,bob,alice,99999,USD,k2",
    "transfer,alice,carol,100,USD,k3",
    "payout,alice,acme supplies,1234,USD,p1",
    "payout,alice,blocked co,1000,USD,p2",
    "balance,alice",
    "balance,bob",
    "notify",
]

ADAPTER_SETS = [
    ("memory", Config()),
    ("sqlite", Config(store="sqlite")),
    ("memory, 4 shards", Config(shards=4)),
    ("sqlite, 4 shards", Config(store="sqlite", shards=4)),
    ("sqlite, 4 shards, fake payments, jsonl notifier", Config(store="sqlite", shards=4, payments="fake",
                                                               notifier="jsonl")),
]

BAD_CORE_MODULE = """\
import sqlite3
import time
from ..adapters.memory import memory_store
mod = __import__("random")
"""


def ports_and_adapters() -> dict:
    """Example 1: the same script on five adapter sets; the core's import boundary."""
    rows, first = [], None
    for name, config in ADAPTER_SETS:
        clock = FakeClock(0)
        app = build(config, clock=clock, ids=SequentialIds(), now=lambda c=clock: c.now_ms() / 1000,
                    sleep_ms=lambda ms, c=clock: c.advance(ms))
        _reset_statements(app.store)
        if app.config.notifier == "jsonl":
            app.notifier.__init__(None)  # write to memory, not to a file in /tmp
        if app.switch is not None:
            app.switch.declined_beneficiaries.add("BLOCKED-CO")
        else:
            app.payments.decline_beneficiaries.add("blocked co")
        results = run_batch(app, SCRIPT)
        outcomes = [[r["command"], r["result"], r.get("code") or r.get("error"), r.get("replayed", False)]
                    for r in results]
        balances = {a.id: a.balance for a in app.store.all_accounts()}
        calls = app.registry.get("port_calls_total")
        port_calls = {port: int(sum(v for k, v in calls._values.items() if dict(k)["port"] == port))
                      for port in ("repository", "payments", "notifier")}
        statements = sum(getattr(b, "statements", 0) for b in app.store.backends)
        row = {"adapters": name, "repository": app.adapters["repository"], "payments": app.adapters["payments"],
               "notifier": app.adapters["notifier"], "outcomes": outcomes, "balances": balances,
               "notifications": len(app.notifier.delivered_ids()), "port_calls": port_calls,
               "commits": int(sum(v for k, v in calls._values.items() if dict(k)["operation"] == "commit")),
               "sql_statements": statements,
               "legacy_lines": [list(t) for t in getattr(app.payments, "translated", [])]}
        first = first or row
        row["same_outcomes_as_first"] = row["outcomes"] == first["outcomes"]
        row["same_balances_as_first"] = row["balances"] == first["balances"]
        rows.append(row)
        app.close()
    report = check_package(ROOT)
    bad = imports_in_source(BAD_CORE_MODULE, "bank.domain.bad")
    return {
        "script": SCRIPT,
        "runs": rows,
        "boundary": {"files": len(report.files), "violations": len(report.violations),
                     "imports": sorted({m for ms in report.imports.values() for m in ms if not m.startswith("bank.")}),
                     "core_modules": sorted({m for ms in report.imports.values() for m in ms
                                             if m.startswith("bank.")})},
        "boundary_bad_module": [{"line": line, "module": m, "allowed": is_allowed(m)} for line, m in bad],
    }


# ---------------------------------------------------------------------------
# 2. concurrency and idempotency
# ---------------------------------------------------------------------------
def _two_tellers(check_versions: bool) -> dict:
    store = Store([MemoryBackend(check_versions=check_versions)])
    _service(store).open_account(OpenAccount("alice", "Alice", "USD", 10_000))
    u1, u2 = store(), store()
    a1, a2 = u1.accounts.get("alice"), u2.accounts.get("alice")
    read = [a1.balance, a2.balance]
    u1.accounts.append_entry(a1.apply(-3_000, "teller-1", 1))
    u1.accounts.save(a1)
    u1.commit()
    u2.accounts.append_entry(a2.apply(-2_000, "teller-2", 2))
    u2.accounts.save(a2)
    try:
        u2.commit()
        second = "committed"
    except ConcurrencyConflict:
        second = "conflict, retried on fresh data"
        with store() as u3:
            a3 = u3.accounts.get("alice")
            u3.accounts.append_entry(a3.apply(-2_000, "teller-2", 3))
            u3.accounts.save(a3)
            u3.commit()
    final = store.all_accounts()[0]
    ledger = store.backends[0].ledger["alice"]
    return {"store": "versioned (UPDATE ... WHERE version = ?)" if check_versions else "last writer wins",
            "both_read": read, "second_commit": second, "final_balance": final.balance, "expected_balance": 5_000,
            "lost_update": final.balance != 5_000,
            "ledger": [[e.n, e.ref, e.amount, e.balance_after] for e in ledger]}


def _hot_account(k: int) -> dict:
    """``k`` debits of one account that all read before any commits; each round exactly one wins."""
    store = memory_store()
    _service(store).open_account(OpenAccount("hot", "Hot", "USD", 1_000_000))
    pending, attempts, tried, round_no = list(range(k)), [0] * k, 0, 0
    while pending:
        round_no += 1
        uows = []
        for i in pending:
            u = store()
            a = u.accounts.get("hot")
            u.accounts.append_entry(a.apply(-10, f"debit-{i}", round_no))
            u.accounts.save(a)
            uows.append((i, u))
        left = []
        for i, u in uows:
            attempts[i] += 1
            tried += 1
            try:
                u.commit()
            except ConcurrencyConflict:
                left.append(i)
        pending = left
    return {"concurrent_debits": k, "attempts": attempts, "commits_tried": tried, "conflicts": tried - k,
            "work_per_debit": round(tried / k, 2), "final_balance": store.all_accounts()[0].balance}


def concurrency() -> dict:
    """Example 2: lost update, hot-row retries, idempotent commands."""
    lost = [_two_tellers(False), _two_tellers(True)]
    hot = [_hot_account(k) for k in (2, 5, 10)]

    store, payments = memory_store(), FakePaymentGateway()
    svc = _service(store, payments)
    for account_id, balance in (("alice", 10_000), ("bob", 0)):
        svc.open_account(OpenAccount(account_id, account_id.title(), "USD", balance))
    steps = []

    def step(label, fn):
        try:
            o = fn()
            steps.append({"step": label, "result": o.kind, "code": o.code, "replayed": o.replayed,
                          "attempts": o.attempts, "id": o.body.get("id")})
        except IdempotencyKeyReused as err:
            steps.append({"step": label, "result": "error", "code": err.code, "replayed": False, "attempts": 1,
                          "id": None})

    step("transfer 2,500 with key k1", lambda: svc.transfer(TransferMoney("alice", "bob", 2_500, "USD", "k1")))
    step("retry, same key and body", lambda: svc.transfer(TransferMoney("alice", "bob", 2_500, "USD", "k1")))
    step("same key, amount 9,999", lambda: svc.transfer(TransferMoney("alice", "bob", 9_999, "USD", "k1")))
    step("transfer 50,000 with key k2", lambda: svc.transfer(TransferMoney("alice", "bob", 50_000, "USD", "k2")))
    step("retry of k2 after a deposit", lambda: (_deposit(store, "alice", 60_000),
                                                 svc.transfer(TransferMoney("alice", "bob", 50_000, "USD", "k2")))[1])

    gate = Gate(2)
    parties = [BankService(gate.factory(store, i), payments, RecordingNotifier(), FakeClock(0),
                           SequentialIds("ab"[i])) for i in range(2)]
    cmd = TransferMoney("alice", "bob", 700, "USD", "k3")
    dup = _run_parties([lambda p=p: p.transfer(cmd) for p in parties])
    debits = [e for e in store.backends[0].ledger["alice"] if e.amount == -700]
    return {
        "lost_update": lost,
        "hot_account": hot,
        "idempotency": steps,
        "concurrent_duplicates": {"outcomes": [[o.kind, o.replayed, o.attempts] for o in dup],
                                  "same_transfer_id": dup[0].body["id"] == dup[1].body["id"],
                                  "debits_applied": len(debits)},
        "final_balances": {a.id: a.balance for a in store.all_accounts()},
    }


def _deposit(store: Store, account_id: str, amount: int, ref: str = "deposit") -> None:
    with store() as uow:
        account = uow.accounts.get(account_id)
        uow.accounts.append_entry(account.apply(amount, ref, 0))
        uow.accounts.save(account)
        uow.commit()


# ---------------------------------------------------------------------------
# 3. transactions across ports
# ---------------------------------------------------------------------------
class InlineNotifyService(BankService):
    """The bug the outbox prevents: notify before the commit has decided anything."""

    def _committed(self, uow) -> bool:
        for e in list(uow._events):
            self.notifier.send(Notification(e.id, e.account_id, e.type, render(e)))
        return super()._committed(uow)


def _notify_mode(inline: bool) -> dict:
    store = memory_store()
    setup = _service(store)
    for account_id, balance in (("alice", 10_000), ("bob", 0), ("carol", 0)):
        setup.open_account(OpenAccount(account_id, account_id.title(), "USD", balance))
    setup.dispatch_notifications()
    notifier, gate = RecordingNotifier(), Gate(2)
    cls = InlineNotifyService if inline else BankService
    # Each party has its own id namespace, so ids do not depend on which thread runs first.
    svcs = [cls(gate.factory(store, i), FakePaymentGateway(), notifier, FakeClock(0), SequentialIds("ab"[i]))
            for i in range(2)]
    out = _run_parties([lambda: svcs[0].transfer(TransferMoney("alice", "carol", 100, "USD", "other")),
                        lambda: svcs[1].transfer(TransferMoney("alice", "bob", 2_500, "USD", "k1"))])
    if not inline:
        svcs[0].dispatch_notifications()
    committed = {e.ref for a in ("alice", "bob", "carol") for e in store.backends[0].ledger[a]}
    phantom = [n.text for n in notifier.delivered if "(" in n.text and n.text.split("(")[1].split(")")[0]
               not in committed]
    return {"mode": "notify inside the transaction" if inline else "outbox, sent after commit",
            "attempts_of_k1": out[1].attempts, "notifications": len(notifier.delivered),
            "about_transfers_that_never_happened": len(phantom), "phantom_texts": phantom}


def _notifier_outage(kind: str) -> dict:
    notifier = RecordingNotifier() if kind == "memory" else JsonlNotifier()
    store = memory_store()
    svc = _service(store, notifier=notifier)
    for account_id in ("alice", "bob"):
        svc.open_account(OpenAccount(account_id, account_id.title(), "USD", 5_000))
    svc.dispatch_notifications()
    broken = notifier.stream if kind == "jsonl" else None
    if kind == "memory":
        notifier.available = False
    else:
        notifier.stream = _ClosedStream()
    transfer = svc.transfer(TransferMoney("alice", "bob", 1_000, "USD", "k1"))
    during = svc.dispatch_notifications()
    if kind == "memory":
        notifier.available = True
    else:
        notifier.stream = broken
    after = svc.dispatch_notifications()
    before_resend = len(notifier.delivered_ids())
    # A crash after sending but before "mark sent": the relay sends every event again.
    events = [e for b in store.backends for e in b.events.values()]
    for e, _ in events:
        notifier.send(Notification(e.id, e.account_id, e.type, render(e)))
    return {"notifier": kind, "transfer": transfer.kind, "dispatch_during_outage": during,
            "dispatch_after": after, "delivered": before_resend,
            "delivered_after_resending_everything": len(notifier.delivered_ids())}


class _ClosedStream:
    def write(self, _):
        raise OSError("disk full")

    def flush(self):
        pass


def _cross_shard(kind: str, atomic: bool) -> dict:
    store = (memory_store(2, atomic=atomic) if kind == "memory" else sqlite_store(2, atomic=atomic))
    names = [f"user-{i:02d}" for i in range(40)]
    src = next(n for n in names if store.shard_of(n) == 0)
    dst = next(n for n in names if store.shard_of(n) == 1)
    svc = _service(store)
    svc.open_account(OpenAccount(src, "Source", "USD", 10_000))
    svc.open_account(OpenAccount(dst, "Destination", "USD", 0))
    before = _total(store)
    fired = []

    def fault(point: str) -> None:
        if point in ("prepared:0", "committed:0") and not fired:
            fired.append(point)
            _deposit(store, dst, 100, "concurrent-deposit")

    store.fault = fault
    outcome = svc.transfer(TransferMoney(src, dst, 2_500, "USD", "x1"))
    store.fault = None
    debits = [e for e in svc.statement(src) if e["amount"] == -2_500]
    after = _total(store)
    store.close()
    return {"backend": kind, "commit": "all shards or none (2PC in one process)" if atomic else "shard by shard",
            "interrupted_at": fired[0], "attempts": outcome.attempts, "debits_of_source": len(debits),
            "source_balance": 10_000 - 2_500 * len(debits), "money_before": before + 100, "money_after": after,
            "money_lost": before + 100 - after}


def transactions() -> dict:
    """Example 3: outbox against inline notification, notifier outage, cross-shard atomicity."""
    return {
        "notify": [_notify_mode(True), _notify_mode(False)],
        "notifier_outage": [_notifier_outage("memory"), _notifier_outage("jsonl")],
        "cross_shard": [_cross_shard(kind, atomic) for kind in ("memory", "sqlite") for atomic in (False, True)],
    }


# ---------------------------------------------------------------------------
# 4. anti-corruption layer
# ---------------------------------------------------------------------------
def _translations() -> list[dict]:
    clock = FakeClock(0)
    switch = LegacySwitch(clock.sleep_ms, base_ms=40, tail_ms=0)
    switch.declined_beneficiaries.add("BLOCKED-CO")
    gateway = LegacyPaymentGateway(switch, timeout_ms=1_000)
    cases = [("po_000001", "acme supplies", 1_234, "USD", False), ("po_000002", "tokyo-trading", 1_500, "JPY", False),
             ("po_000003", "blocked co", 1_000, "USD", False), ("po_000004", "bad/name", 500, "EUR", False),
             ("po_000005", "acme supplies", 99, "GBP", True)]
    rows = []
    for payout_id, beneficiary, amount, ccy, down in cases:
        switch.down = down
        before = len(gateway.translated)
        try:
            receipt = gateway.pay_out(PayoutRequest(payout_id, beneficiary, amount, ccy))
            outcome = f"PayoutReceipt({receipt.external_ref})"
        except Exception as err:  # noqa: BLE001 - the domain error is the result
            outcome = f"{type(err).__name__}({err})"
        line, answer = gateway.translated[before]
        rows.append({"payout": payout_id, "domain": f"{amount} {ccy} to {beneficiary!r}", "legacy_request": line,
                     "legacy_answer": answer, "domain_outcome": outcome})
    return rows


def _timeout_resume(query_first: bool) -> dict:
    clock = FakeClock(0)
    switch = LegacySwitch(clock.sleep_ms, base_ms=40, tail_ms=0, slow_prob=1.0, slow_ms=3_000)
    gateway = LegacyPaymentGateway(switch, timeout_ms=1_000, query_before_retry=query_first)
    store = memory_store()
    svc = _service(store, gateway, clock=clock)
    svc.open_account(OpenAccount("alice", "Alice", "USD", 10_000))
    first = svc.payout(RequestPayout("alice", "acme supplies", 2_000, "USD", "p1"))
    switch.slow_prob = 0.0
    clock.advance(5_000)
    resumed = svc.resume_payouts(min_age_ms=2_000)
    retry = svc.payout(RequestPayout("alice", "acme supplies", 2_000, "USD", "p1"))
    paid = len(switch.payments)
    return {"status_query_before_retry": query_first, "first_answer": [first.kind, first.code],
            "resume": resumed, "client_retry": [retry.kind, retry.replayed], "pay_calls": switch.calls["PAY"],
            "stat_calls": switch.calls.get("STAT", 0), "payments_at_switch": paid,
            "debited": 10_000 - svc.get_account("alice")["balance"], "paid_out": 2_000 * paid,
            "double_payout": paid > 1}


def _breaker_run(breaker_on: bool) -> dict:
    clock = FakeClock(0)
    switch = LegacySwitch(clock.sleep_ms, base_ms=40, tail_ms=0)
    breaker = CircuitBreaker(clock, window=20, min_calls=10, failure_rate=0.5, open_ms=5_000) if breaker_on else None
    gateway = LegacyPaymentGateway(switch, timeout_ms=1_000, breaker=breaker)
    store = memory_store()
    svc = _service(store, gateway, clock=clock)
    svc.open_account(OpenAccount("alice", "Alice", "USD", 10_000_000))
    outage = (10_000, 40_000)
    waited, kinds, timeline = 0.0, Tally(), []
    calls_in_outage = 0
    for i in range(120):
        start = max(clock.now_ms(), i * 500.0)
        clock.advance(start - clock.now_ms())
        in_outage = outage[0] <= start < outage[1]
        switch.hang_ms = 30_000 if in_outage else None
        calls_before = switch.calls["PAY"] + switch.calls.get("STAT", 0)
        o = svc.payout(RequestPayout("alice", f"supplier-{i}", 100, "USD", f"p{i}"))
        took = clock.now_ms() - start
        calls_in_outage += (switch.calls["PAY"] + switch.calls.get("STAT", 0) - calls_before) if in_outage else 0
        if in_outage:
            waited += took
        kinds[o.kind if o.kind != "pending" else f"pending ({o.code})"] += 1
        if i % 4 == 0:
            timeline.append([round(start / 1000, 1), o.kind, o.code, round(took)])
    switch.hang_ms = None
    clock.advance(1_000)
    resumed = svc.resume_payouts()
    refs = switch.paid_refs()
    return {"breaker": breaker_on, "payouts": 120, "answers": dict(sorted(kinds.items())),
            "switch_calls_during_outage": calls_in_outage, "seconds_waited_during_outage": round(waited / 1000, 1),
            "transitions": [[round(t / 1000, 1), a, b] for t, a, b in (breaker.transitions if breaker else [])],
            "rejected_by_breaker": breaker.rejected if breaker else 0, "resumed_after_outage": resumed,
            "payments_at_switch": len(refs), "double_payouts": len(refs) - len(set(refs)),
            "timeline": timeline}


def anti_corruption() -> dict:
    """Example 4: translation, timeout then resume, breaker during an outage."""
    return {"translations": _translations(),
            "timeout_then_resume": [_timeout_resume(True), _timeout_resume(False)],
            "breaker": [_breaker_run(False), _breaker_run(True)]}


# ---------------------------------------------------------------------------
# 5. sharding and rebalancing
# ---------------------------------------------------------------------------
def _commit_shares(store: Store, svc: BankService, transfers: list[tuple]) -> tuple[list[int], int]:
    """Run transfers; count commits per shard (a cross-shard commit counts on both)."""
    per_shard = [0] * len(store.backends)
    cross = 0
    for src, dst, amount, key in transfers:
        shards = {store.shard_of(src), store.shard_of(dst)}
        svc.transfer(TransferMoney(src, dst, amount, "USD", key))
        for s in shards:
            per_shard[s] += 1
        cross += len(shards) > 1
    return per_shard, cross


def _sharding_run(kind: str) -> dict:
    store = memory_store(4) if kind == "memory" else sqlite_store(4)
    new_backend = (lambda i: MemoryBackend(f"memory-{i}")) if kind == "memory" else (
        lambda i: SqliteBackend(":memory:", f"sqlite-{i}"))
    svc = _service(store)
    service_id = id(svc)
    accounts = [f"acc-{i:03d}" for i in range(200)]
    for a in accounts:
        svc.open_account(OpenAccount(a, a, "USD", 100_000))
    rng = random.Random(11)
    batch = [(*rng.sample(accounts, 2), rng.randint(1, 500), f"t-{i}") for i in range(400)]
    per_shard, cross = _commit_shares(store, svc, batch)
    before_per_shard = store.accounts_per_shard()
    money_before = _total(store)

    report = store.add_shard(new_backend(4))
    moved_accounts = {a for a in accounts if store.shard_of(a) == 4}
    retries = [svc.transfer(TransferMoney(s, d, amt, "USD", key)) for s, d, amt, key in batch[:100]]
    replayed = sum(o.replayed for o in retries)
    retried_moved = sum(1 for s, _, _, _ in batch[:100] if s in moved_accounts)

    hot = "acc-007"
    hot_batch = [((hot, rng.choice(accounts)) if rng.random() < 0.3 else tuple(rng.sample(accounts, 2)))
                 for _ in range(400)]
    hot_batch = [(s, d, 10, f"h-{i}") for i, (s, d) in enumerate(hot_batch) if s != d]
    hot_before, _ = _commit_shares(store, svc, hot_batch)
    hot_slot = slot_of(hot, store.router.slots)
    store.backends.append(new_backend(5))
    isolate = store.move_slots({hot_slot: 5})
    hot_after, _ = _commit_shares(store, svc, [(s, d, a, k + "-again") for s, d, a, k in hot_batch])
    result = {
        "backend": kind, "accounts": len(accounts), "slots": store.router.slots,
        "accounts_per_shard_4": before_per_shard, "transfers": len(batch), "cross_shard_transfers": cross,
        "commits_per_shard_4": per_shard,
        "add_shard": {"slots_moved": report.slots_moved, "accounts_moved": report.accounts_moved,
                      "rows_moved": report.rows_moved, "accounts_per_shard": report.accounts_per_shard},
        "retries_after_rebalance": {"retried": len(retries), "replayed": replayed,
                                    "from_moved_accounts": retried_moved, "ran_again": len(retries) - replayed},
        "money_before": money_before, "money_after": _total(store),
        "hot_account": {"account": hot, "slot": hot_slot, "share_of_transfers": round(
            sum(1 for s, _, _, _ in hot_batch if s == hot) / len(hot_batch), 2),
            "accounts_in_its_slot": isolate.accounts_moved,
            "commits_per_shard_before": hot_before, "busiest_share_before": round(max(hot_before) / len(hot_batch), 2),
            "commits_per_shard_after": hot_after, "busiest_share_after": round(max(hot_after) / len(hot_batch), 2)},
        "same_service_object": id(svc) == service_id,
        "final_balances_digest": sum(int(a.id[4:]) * a.balance for a in store.all_accounts()) % 1_000_003,
    }
    store.close()
    return result


def sharding() -> dict:
    """Example 5: routing, rebalancing, hot account; memory and sqlite agree."""
    runs = [_sharding_run("memory"), _sharding_run("sqlite")]
    return {"runs": runs, "same_balances": runs[0]["final_balances_digest"] == runs[1]["final_balances_digest"]}


# ---------------------------------------------------------------------------
# 6. testing pyramid
# ---------------------------------------------------------------------------
def _scenario_counts(layer: str) -> dict:
    clock, registry = FakeClock(0), Registry()
    if layer == "e2e":
        app = build(Config(store="sqlite", payments="fake"), clock=clock, registry=registry,
                    now=lambda: clock.now_ms() / 1000)
        _reset_statements(app.store)
        server = make_server(app)
        serve_in_background(server, poll_interval=0.005)
        conn = http.client.HTTPConnection("127.0.0.1", server.server_address[1], timeout=10)
        trips = 0

        def call(method, path, body=None, key=None):
            nonlocal trips
            headers = {"Content-Type": "application/json", **({"Idempotency-Key": key} if key else {})}
            conn.request(method, path, body=json.dumps(body).encode() if body else None, headers=headers)
            r = conn.getresponse()
            trips += 1
            return r.status, json.loads(r.read())

        call("POST", "/accounts", {"id": "alice", "owner": "Alice", "currency": "USD", "opening_balance": 10_000})
        call("POST", "/accounts", {"id": "bob", "owner": "Bob", "currency": "USD"})
        call("POST", "/transfers", {"from": "alice", "to": "bob", "amount": 2_500, "currency": "USD"}, "k1")
        call("POST", "/transfers", {"from": "alice", "to": "bob", "amount": 2_500, "currency": "USD"}, "k1")
        _, alice = call("GET", "/accounts/alice")
        conn.close()
        server.shutdown()
        server.server_close()
        calls = registry.get("port_calls_total")
        statements = sum(b.statements for b in app.store.backends)
        app.close()
        return {"layer": "end to end", "what_runs": "HTTP adapter + core + sqlite + fake payments",
                "port_calls": int(calls.total()), "sql_statements": statements, "http_round_trips": trips,
                "threads": "server thread per connection", "alice_balance": alice["balance"]}
    observer = PortObserver(registry, now=lambda: clock.now_ms() / 1000)
    store = memory_store() if layer == "unit" else sqlite_store()
    _reset_statements(store)
    svc = BankService(timed_uow_factory(store, store.name, observer),
                      timed_port(FakePaymentGateway(), "payments", "fake", observer, {"pay_out"}),
                      timed_port(RecordingNotifier(), "notifier", "memory", observer, {"send"}), clock,
                      SequentialIds())
    svc.open_account(OpenAccount("alice", "Alice", "USD", 10_000))
    svc.open_account(OpenAccount("bob", "Bob", "USD", 0))
    svc.transfer(TransferMoney("alice", "bob", 2_500, "USD", "k1"))
    svc.transfer(TransferMoney("alice", "bob", 2_500, "USD", "k1"))
    balance = svc.get_account("alice")["balance"]
    return {"layer": "core unit" if layer == "unit" else "adapter contract",
            "what_runs": "core + in-memory store + fakes" if layer == "unit" else "core + sqlite store + fakes",
            "port_calls": int(registry.get("port_calls_total").total()),
            "sql_statements": sum(getattr(b, "statements", 0) for b in store.backends), "http_round_trips": 0,
            "threads": "none", "alice_balance": balance}


def testing_pyramid() -> dict:
    """Example 6: the same scenario (open two accounts, transfer, retry, read) at three test layers."""
    return {"scenario": "open alice and bob, transfer 2,500 with key k1, retry it, read alice",
            "layers": [_scenario_counts("unit"), _scenario_counts("contract"), _scenario_counts("e2e")]}
