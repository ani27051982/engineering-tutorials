"""``make load-test``: the deterministic simulation, then a short real HTTP run, then test-layer timings.

Part 1 prints the two tables of :mod:`bank.simulation` (virtual clock, the
same numbers on every machine; the regression suite checks them against
``tests/regression/golden/load_simulation.json``).

Part 2 starts the real HTTP API in this process on a free port (port 0),
on four sharded sqlite3 databases and the legacy payment switch behind the
anti-corruption layer (1 ms latency), and sends a few thousand requests from
eight client threads over keep-alive connections: transfers between 40
accounts (a third of them from 4 hot accounts, so optimistic conflicts are
real), 20% of them sent a second time from *another* thread with the same
Idempotency-Key, and some payouts. Halfway through it adds a fifth shard
with ``POST /admin/shards`` while traffic flows. Timings depend on the
machine, so the run only *checks correctness*: no 5xx, every key moved money
exactly once, duplicates got byte-identical answers, money is conserved, and
the replay counter on ``/metrics`` equals the replays the clients saw.

Part 3 times one scenario at the three test layers (machine-dependent).

Exit status 1 if any check fails.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import random
import sys
import threading
import time
from typing import Any

from bank.adapters.http_api import make_server, serve_in_background
from bank.bootstrap import Config, build
from bank.domain.model import PENDING, SUCCEEDED
from bank.examples import _scenario_counts
from bank.metrics import Histogram, nearest_rank, parse_prometheus_text
from bank.simulation import COMMIT_MS, _all_payouts, run_all


def _lat(lat: dict) -> str:
    return f"{lat['p50']:>9,.1f}{lat['p95']:>9,.1f}{lat['p99']:>9,.1f}"


def print_simulation(results: dict) -> None:
    """Print the two simulation tables."""
    first = results["partitioning"][0]["config"]
    print(f"Simulation (virtual clock, deterministic, drives the real core and adapters). Table 1: "
          f"{first['rate_per_s']:,.0f} requests/s for {first['duration_s']:.0f} s, {first['accounts']:,} accounts,")
    print(f"{first['hot_share']:.0%} of transfers from {first['hot_accounts']} hot accounts, "
          f"{first['payout_share']:.0%} payouts, {first['workers']} server workers; sqlite commit "
          f"{COMMIT_MS['sqlite']:.1f} ms per shard (+{first['two_pc_ms']} ms when a transfer spans two shards).")
    head = (f"{'configuration':<40}{'done/s':>8}{'p50':>9}{'p95':>9}{'p99':>9}{'xfer p99':>10}{'queued p99':>11}"
            f"{'repo p99':>10}{'busiest':>9}{'x-shard':>9}{'money ok':>9}")
    print("\n1. Repository adapter and partitioning (latency in ms; busiest = demand on the busiest shard, "
          "1.00 = always busy)\n" + head)
    for r in results["partitioning"]:
        print(f"{r['config']['name']:<40}{r['throughput_per_s']:>8,.0f}{_lat(r['latency_ms'])}"
              f"{r['transfer_latency_ms']['p99']:>10,.1f}{r['queued_for_worker_ms']['p99']:>11,.1f}"
              f"{r['ports']['repository']['p99_ms']:>10,.2f}{r['busiest_shard_load']:>9.2f}"
              f"{r['cross_shard_share']:>9.0%}{'yes' if r['money_conserved'] else 'NO':>9}")
        if r["rebalance"]:
            rb = r["rebalance"]
            print(f"{'':<40}rebalance moved {rb['slots_moved']} slots, {rb['accounts_moved']} accounts, "
                  f"{rb['rows_moved']:,} rows; the core did not change")
    acl = results["anti_corruption"][0]["config"]
    print(f"\n2. Payment port through the anti-corruption layer: {acl['rate_per_s']:,.0f} requests/s for "
          f"{acl['duration_s']:.0f} s, {acl['payout_share']:.0%} payouts, the legacy switch hangs from "
          f"{acl['outage'][0]:.0f} s to {acl['outage'][1]:.0f} s")
    print(f"and {acl['legacy_slow_prob']:.0%} of calls take {acl['legacy_slow_ms']:,.0f} ms (processed, but past "
          f"the timeout); {acl['workers']} workers shared by transfers and payouts.")
    head2 = (f"{'configuration':<50}{'done/s':>8}{'p50':>9}{'p95':>9}{'p99':>9}{'xfer p99':>10}{'pay p99':>10}"
             f"{'rejected':>9}{'drained':>9}{'double':>8}")
    print(head2)
    for r in results["anti_corruption"]:
        drained = r["payouts_drained_after_s"]
        print(f"{r['config']['name']:<50}{r['throughput_per_s']:>8,.0f}{_lat(r['latency_ms'])}"
              f"{r['transfer_latency_ms']['p99']:>10,.1f}{r['ports']['payments']['p99_ms']:>10,.0f}"
              f"{r['breaker_rejected']:>9,}{'never' if drained is None else f'{drained:.1f} s':>9}"
              f"{r['double_payouts']:>8}")


def _request(conn: http.client.HTTPConnection, method: str, path: str, body: dict | None = None,
             key: str | None = None, rid: str | None = None) -> tuple[int, bytes, dict]:
    headers = {"Content-Type": "application/json"}
    if key:
        headers["Idempotency-Key"] = key
    if rid:
        headers["X-Request-ID"] = rid
    conn.request(method, path, body=json.dumps(body).encode() if body is not None else None, headers=headers)
    resp = conn.getresponse()
    return resp.status, resp.read(), {k.lower(): v for k, v in resp.getheaders()}


def run_http_load(transfers: int = 3_000, clients: int = 8, accounts: int = 40, hot: int = 4,
                  seed: int = 7) -> dict[str, Any]:
    """Drive the real HTTP API with ``clients`` threads; return timings and the checks."""
    app = build(Config(store="sqlite", shards=4, payments="legacy", legacy_base_ms=1.0, legacy_tail_ms=0.5,
                       payment_timeout_ms=1_000))
    server = make_server(app)
    serve_in_background(server)
    port = server.server_address[1]
    rng = random.Random(seed)
    names = [f"acct-{i:02d}" for i in range(accounts)]
    initial = 10**9
    setup = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    for name in names:
        status, raw, _ = _request(setup, "POST", "/accounts", {"id": name, "owner": name, "currency": "USD",
                                                               "opening_balance": initial})
        assert status == 201, raw
    setup.close()  # it opens again for /metrics; the server ends a connection that is silent for 10 s

    plan: list[list[tuple[str, int]]] = [[] for _ in range(clients)]
    work: list[tuple[str, str, dict]] = []
    for i in range(transfers):
        if rng.random() < 0.05:
            body = {"account": names[rng.randrange(accounts)], "beneficiary": f"supplier {i % 9}",
                    "amount": 100 + rng.randrange(5_000), "currency": "USD"}
            work.append(("/payouts", f"pay-{i:05d}", body))
        else:
            src = names[rng.randrange(hot)] if rng.random() < 0.33 else names[rng.randrange(accounts)]
            dst = names[rng.randrange(accounts)]
            while dst == src:
                dst = names[rng.randrange(accounts)]
            work.append(("/transfers", f"xfer-{i:05d}",
                         {"from": src, "to": dst, "amount": 1 + rng.randrange(10_000), "currency": "USD"}))
        owner = i % clients
        plan[owner].append(("original", i))
        if rng.random() < 0.20:
            other = (owner + 1 + rng.randrange(clients - 1)) % clients
            plan[other].insert(max(0, len(plan[other]) - rng.randrange(3)), ("duplicate", i))

    latency = Histogram("client_latency_seconds", "client-side latency", window=None)
    lock = threading.Lock()
    seen: dict[str, Any] = {"requests": 0, "replays": 0, "5xx": 0, "unexpected": [], "bodies": {},
                            "differs": 0, "503": 0}
    half = sum(len(p) for p in plan) // 2
    rebalance: dict[str, Any] = {}

    def client(index: int) -> None:
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=30)
        backoff = random.Random(seed * 100 + index)
        for n, (_kind, i) in enumerate(plan[index]):
            path, key, body = work[i]
            for attempt in range(50):
                started = time.perf_counter()
                status, raw, headers = _request(conn, "POST", path, body, key, f"load-{index}-{n}-{attempt}")
                latency.observe(time.perf_counter() - started)
                if status != 503:
                    break
                # too much contention on a hot account: retry with the SAME key (safe, it is idempotent)
                with lock:
                    seen["503"] += 1
                time.sleep(backoff.uniform(0.002, 0.004 * (attempt + 1)))
            with lock:
                seen["requests"] += 1
                if seen["requests"] == half and not rebalance:
                    rebalance["at_request"] = half
                if status >= 500:
                    seen["5xx"] += 1
                elif status not in (201, 202, 402):
                    seen["unexpected"].append((status, raw[:80]))
                if headers.get("idempotent-replayed") == "true":
                    seen["replays"] += 1
                if status in (201, 402):
                    first = seen["bodies"].setdefault(key, raw)
                    seen["differs"] += first != raw
        conn.close()

    def rebalancer() -> None:
        while not rebalance and any(t.is_alive() for t in threads):
            time.sleep(0.005)
        if rebalance:
            conn = http.client.HTTPConnection("127.0.0.1", port, timeout=30)
            status, raw, _ = _request(conn, "POST", "/admin/shards")
            rebalance.update(status=status, **json.loads(raw))
            conn.close()

    threads = [threading.Thread(target=client, args=(c,)) for c in range(clients)]
    started = time.perf_counter()
    for t in threads:
        t.start()
    mover = threading.Thread(target=rebalancer)
    mover.start()
    for t in threads:
        t.join()
    mover.join()
    elapsed = time.perf_counter() - started
    # finish payouts that timed out (none expected at 1 ms; a claim must run out first) and send the outbox
    give_up = time.monotonic() + 10
    while app.store.read_all(lambda b: b.pending_payouts(1)) and time.monotonic() < give_up:
        app.service.resume_payouts()
        time.sleep(0.05)
    while app.service.dispatch_notifications(limit=1_000)["sent"]:
        pass

    _, metrics_raw, _ = _request(setup, "GET", "/metrics")
    metrics = parse_prometheus_text(metrics_raw.decode())
    setup.close()
    balances = 0
    debits: dict[str, int] = {}
    for name in names:
        for entry in app.service.statement(name):
            ref = entry["ref"].split(":")[0]
            if entry["amount"] < 0 and not entry["ref"].endswith(":refund"):
                debits[ref] = debits.get(ref, 0) + 1
        balances += app.service.get_account(name)["balance"]
    payouts = app.store.read_all(_all_payouts)
    paid_out = sum(p.amount for p in payouts if p.status == SUCCEEDED)
    transfer_ids = {json.loads(b)["id"] for k, b in seen["bodies"].items()
                    if k.startswith("xfer-") and "id" in json.loads(b)}
    expected = transfer_ids | {p.id for p in payouts}
    keys_once = set(debits) == expected and all(n == 1 for n in debits.values())
    pending = sum(p.status == PENDING for p in payouts)
    port_p99 = {}
    hist = app.registry.get("port_call_duration_seconds")
    for labels in hist.label_sets():
        port_p99[labels["port"]] = round(hist.quantile(0.99, **labels) * 1000, 3)
    server.shutdown()
    server.server_close()
    switch_refs = app.switch.paid_refs()
    app.close()
    replays_metric = metrics.get("bank_idempotent_replays_total", -1)
    checks = {
        "no 5xx left after retrying 503s, no unexpected status": seen["5xx"] == 0 and not seen["unexpected"],
        "every key moved money exactly once": keys_once,
        "no payout left pending": pending == 0,
        "duplicates got byte-identical answers": seen["differs"] == 0,
        "money conserved (balances + paid out = opening)": balances + paid_out == initial * accounts,
        "no payout sent twice to the switch": len(switch_refs) == len(set(switch_refs)),
        "replays on /metrics = replays clients saw": replays_metric == seen["replays"],
        "rebalance answered 200 mid-run": rebalance.get("status") == 200,
    }
    return {
        "requests": seen["requests"], "seconds": round(elapsed, 2),
        "requests_per_s": round(seen["requests"] / elapsed, 0),
        "latency_ms": {q: round(latency.quantile(v) * 1000, 2) for q, v in (("p50", 0.5), ("p95", 0.95),
                                                                            ("p99", 0.99))},
        "replays": seen["replays"], "contention_503s_retried": seen["503"],
        "optimistic_retries": int(metrics.get("bank_optimistic_retries_total", 0)),
        "rebalance": rebalance, "port_p99_ms": dict(sorted(port_p99.items())), "checks": checks,
    }


def time_test_layers(repeats: dict[str, int] | None = None) -> list[dict[str, Any]]:
    """Wall-clock time of one scenario at each test layer (machine-dependent)."""
    repeats = repeats or {"unit": 200, "contract": 100, "e2e": 30}
    rows = []
    for layer, n in repeats.items():
        times = []
        for _ in range(n):
            t = time.perf_counter()
            _scenario_counts(layer)
            times.append((time.perf_counter() - t) * 1000)
        rows.append({"layer": layer, "runs": n, "median_ms": round(nearest_rank(times, 0.5), 3),
                     "p95_ms": round(nearest_rank(times, 0.95), 3)})
    return rows


def main() -> int:
    """Print all three parts; return 1 if a check of the real run failed."""
    t0 = time.perf_counter()
    print_simulation(run_all())
    print(f"(simulation took {time.perf_counter() - t0:.1f} s of wall time)\n")
    r = run_http_load()
    lat = r["latency_ms"]
    rb = r["rebalance"]
    print(f"Real HTTP run (machine-dependent): {r['requests']:,} requests from 8 keep-alive clients on 4 sqlite "
          f"shards in {r['seconds']} s = {r['requests_per_s']:,.0f}/s;")
    print(f"client latency p50 {lat['p50']} ms, p95 {lat['p95']} ms, p99 {lat['p99']} ms; {r['replays']} replays, "
          f"{r['optimistic_retries']} optimistic retries;")
    print(f"503 answers (hot accounts) retried with the same key: {r['contention_503s_retried']}; a 5th shard "
          f"added mid-run moved {rb.get('accounts_moved', '?')} accounts ({rb.get('rows_moved', '?')} rows).")
    print("server-side p99 per port (ms): " + ", ".join(f"{p} {v}" for p, v in r["port_p99_ms"].items()))
    for name, ok in r["checks"].items():
        print(f"  [{'ok' if ok else 'FAILED'}] {name}")
    print("\nOne scenario (open 2 accounts, transfer, retry, read) at each test layer (machine-dependent):")
    for row in time_test_layers():
        print(f"  {row['layer']:<9} median {row['median_ms']:>8.3f} ms   p95 {row['p95_ms']:>8.3f} ms   "
              f"({row['runs']} runs)")
    print(f"\nload-test finished in {time.perf_counter() - t0:.1f} s")
    return 0 if all(r["checks"].values()) else 1


if __name__ == "__main__":
    sys.exit(main())
