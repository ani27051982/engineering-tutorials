"""The five worked examples of the README, as functions that return plain data.

Each returns JSON-ready data; ``tests/regression/scenarios.py`` pins them in
``tests/regression/golden/`` and ``python -m idempotency.demo`` (part of
``make run-all``) prints them.

1. :func:`key_lifecycle`: one key from first use to expiry.
2. :func:`concurrent_duplicates`: five requests with one key at once, reject vs wait.
3. :func:`crash_recovery`: a crash before every step, finished by a retry or the worker.
4. :func:`sharding`: key placement against crashes, and a rebalance.
5. :func:`consumer_dedupe`: the same problem on the consumer side of a queue.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
import time

from idempotency import consistency, consumer, placement
from idempotency.clock import FakeClock
from idempotency.cluster import Cluster
from idempotency.rail import ExternalRail
from idempotency.service import DAY_MS, Crash, LeaseLost, TransferService

START = 1_700_000_000_000
BODY = {"from_account": "acc-1", "to": "ext-alice", "amount": 2_500, "currency": "USD", "reference": "invoice-7"}


def _service(**kw) -> tuple[TransferService, FakeClock]:
    clock = FakeClock(START)
    svc = TransferService(clock=clock, lease_ms=kw.pop("lease_ms", 5_000), **kw)
    svc.put_account("acme", "acc-1", 10_000)
    return svc, clock


def key_lifecycle():
    """One key from first use to expiry: replay, 422, per-client scope, stored 402, unstored 400, TTL."""
    svc, clock = _service()
    svc.put_account("globex", "acc-1", 10_000)
    steps = []

    def call(label, client, key, body):
        r = svc.submit(client, key, body)
        out = r.json()
        steps.append({
            "step": label, "client": client, "key": key, "status": r.status, "replayed": r.replayed,
            "transfer": out.get("id"), "error": out.get("error"),
            "payouts": len(svc.rail.movements),
            "balance": svc.get_account(client, "acc-1").balance,
        })
        return r

    first = call("first request", "acme", "k1", BODY)
    reordered = dict(reversed(list(BODY.items())))
    replay = call("retry, same body (keys in another order)", "acme", "k1", reordered)
    call("same key, amount changed", "acme", "k1", {**BODY, "amount": 9_999})
    call("same key from another client", "globex", "k1", BODY)
    call("not enough money", "acme", "k2", {**BODY, "amount": 1_000_000})
    call("retry of the 402", "acme", "k2", {**BODY, "amount": 1_000_000})
    call("malformed amount", "acme", "k3", {**BODY, "amount": "ten"})
    call("fixed, same key", "acme", "k3", {**BODY, "amount": 100})
    key_bytes = svc.get_key("acme", "k1").size_bytes()
    svc.settle("acme", first.json()["id"])
    late = call("retry after the transfer settled", "acme", "k1", BODY)
    clock.advance(DAY_MS)
    purged = svc.purge_expired()
    call("retry 24 h later (key expired)", "acme", "k1", BODY)
    return {
        "steps": steps,
        "first_body": first.body.decode(),
        "replay_identical": replay.body == first.body and late.body == first.body,
        "transfer_now": svc.get_transfer("acme", first.json()["id"]).status,
        "purged_after_ttl": purged,
        "key_bytes": key_bytes,
    }


def concurrent_duplicates():
    """Five requests with one key while the first is inside the rail call: reject vs wait."""
    out = {}
    for policy in ("reject", "wait"):
        rail = ExternalRail()
        rail.gate = threading.Event()
        svc, _ = _service(rail=rail, conflict_policy=policy, wait_s=5.0)
        results: dict[int, object] = {}
        first = threading.Thread(target=lambda: results.__setitem__(0, svc.submit("acme", "k1", BODY)))
        first.start()
        deadline = time.monotonic() + 5
        while svc.get_key("acme", "k1") is None or rail.calls == 0:
            if time.monotonic() > deadline:
                raise RuntimeError("first request never reached the rail")
            time.sleep(0.001)
        others = [threading.Thread(target=lambda i=i: results.__setitem__(i, svc.submit("acme", "k1", BODY)))
                  for i in range(1, 5)]
        for t in others:
            t.start()
        if policy == "reject":
            for t in others:
                t.join()
        rail.gate.set()
        first.join()
        for t in others:
            t.join()
        statuses = [results[i].status for i in range(5)]
        out[policy] = {
            "statuses": statuses,
            "replayed": sum(1 for i in range(5) if results[i].replayed),
            "identical_bodies": len({results[i].body for i in range(5) if results[i].status == 201}),
            "payouts": len(rail.movements),
            "conflicts_409": int(svc.m_conflicts.value(reason="in_progress")),
        }
    out["replica_race"] = consistency.duplicate_race()
    return out


def _crash_once(point):
    fired = []

    def fault(p):
        if p == point and not fired:
            fired.append(p)
            raise Crash(p)

    return fault


def crash_recovery():
    """A crash before every step, finished by the client's retry or by the recovery worker."""
    rows = []
    points = ("before_transfer_created", "before_rail_call", "before_rail_sent", "before_finished")
    for point in points:
        for finisher in ("client retry", "recovery worker"):
            svc, clock = _service(fault=_crash_once(point))
            try:
                svc.submit("acme", "k1", BODY)
            except Crash:
                pass
            left_at = svc.get_key("acme", "k1").recovery_point
            early = svc.submit("acme", "k1", BODY).status
            clock.advance(5_000)
            worker = svc.recover() if finisher == "recovery worker" else []
            final = svc.submit("acme", "k1", BODY)
            rows.append({
                "crash": point, "left_at": left_at, "finisher": finisher, "retry_within_lease": early,
                "worker_finished": [w["from"] for w in worker], "final_status": final.status,
                "final_replayed": final.replayed, "payouts": len(svc.rail.movements),
                "rail_calls": svc.rail.calls, "rail_deduped": svc.rail.deduped,
                "balance": svc.get_account("acme", "acc-1").balance,
            })
    # The rail call needs its own key downstream: without it, the same crash pays twice.
    svc, clock = _service(rail=ExternalRail(dedupe=False), fault=_crash_once("before_rail_sent"))
    try:
        svc.submit("acme", "k1", BODY)
    except Crash:
        pass
    clock.advance(5_000)
    svc.recover()
    no_downstream_key = {"payouts": len(svc.rail.movements), "rail_calls": svc.rail.calls}
    # A transient rail failure: 503, not stored; the retry resumes at transfer_created.
    svc, clock = _service()
    svc.rail.fail_next(1)
    first = svc.submit("acme", "k1", BODY)
    point = svc.get_key("acme", "k1").recovery_point
    second = svc.submit("acme", "k1", BODY)
    transient = {"first": first.status, "left_at": point, "retry": second.status, "retry_replayed": second.replayed,
                 "payouts": len(svc.rail.movements), "transfers": svc.cluster.count("transfers")}
    # Fencing: a request stalls past its lease, a retry takes over and finishes, the old one wakes up.
    svc, clock = _service()
    stalled = svc.begin("acme", "k1", BODY).handle
    svc.run_local(stalled)
    clock.advance(5_000)
    retry = svc.submit("acme", "k1", BODY)
    try:
        svc.call_rail(stalled)
        woke = "called the rail"
    except LeaseLost:
        woke = "fenced (LeaseLost)"
    fencing = {"stalled_token": stalled.token, "retry_status": retry.status,
               "retry_token": svc.get_key("acme", "k1").token, "stalled_request_on_wake": woke,
               "payouts": len(svc.rail.movements), "fenced_total": int(svc.m_fenced.total())}
    return {"rows": rows, "rail_without_downstream_key": no_downstream_key, "transient_rail_failure": transient,
            "fencing": fencing}


def sharding():
    """Key placement against crashes, and a rebalance from 4 to 5 shards with and without the keys."""
    placements = placement.compare()
    rebalance = {}
    for move_keys in (True, False):
        clock = FakeClock(START)
        svc = TransferService(Cluster(4), ExternalRail(), clock, lease_ms=5_000)
        clients = [f"client-{i:03d}" for i in range(200)]
        for c in clients:
            svc.put_account(c, "acc-1", 100_000)
            for k in ("k1", "k2"):
                svc.submit(c, k, {**BODY, "reference": f"{c}-{k}"})
        before = [len(svc.cluster.slots_of(s)) for s in range(4)]
        stats = svc.cluster.add_shard(move_keys=move_keys)
        payouts_before = len(svc.rail.movements)
        replays = new = 0
        moved_clients = 0
        for c in clients:
            moved = svc.cluster.shard_for(c).shard_id == 4
            moved_clients += moved
            for k in ("k1", "k2"):
                r = svc.submit(c, k, {**BODY, "reference": f"{c}-{k}"})
                replays += r.replayed
                new += (r.status == 201 and not r.replayed)
        rebalance["keys moved with accounts" if move_keys else "accounts moved, keys left behind"] = {
            "slots_per_shard_before": before,
            "slots_per_shard_after": [len(svc.cluster.slots_of(s)) for s in range(5)],
            "slots_moved": stats["slots_moved"],
            "rows_moved": stats["rows_moved"],
            "keys_left_behind": stats["keys_left_behind"],
            "clients_moved": moved_clients,
            "retries": 2 * len(clients),
            "replayed": replays,
            "ran_again": new,
            "extra_payouts": len(svc.rail.movements) - payouts_before,
        }
    return {"placement": placements, "rebalance": rebalance}


def consumer_dedupe():
    """Message consumers on one at-least-once stream: naive, dedupe windows, conditional update."""
    return consumer.compare()
