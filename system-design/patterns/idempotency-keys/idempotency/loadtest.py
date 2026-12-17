"""``make load-test``: the deterministic simulation, then a short real HTTP run.

Part 1 prints the two tables of :mod:`idempotency.simulation` (virtual clock,
same numbers on every machine; the regression suite checks them against
``tests/regression/golden/load_simulation.json``).

Part 2 starts the real HTTP API in this process on a free port (port 0) and
sends a few thousand requests from several client threads over keep-alive
connections: every transfer once, 30% of them a second time from *another*
thread (so some duplicates race the original and get 409 or a replay), and
5% followed by the same key with a different amount (must be 422). Timings
depend on the machine, so the run only *checks correctness*: every transfer
was made exactly once, replays are byte-identical, balances add up, and the
replay and conflict counters on ``/metrics`` equal what the clients saw.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import random
import threading
import time

from idempotency.clock import SystemClock
from idempotency.cluster import Cluster
from idempotency.http_api import make_server, serve_in_background
from idempotency.metrics import Histogram, parse_prometheus_text
from idempotency.rail import ExternalRail
from idempotency.service import TransferService
from idempotency.simulation import run_all


def _lat(r: dict) -> str:
    lat = r["latency_ms"]
    return f"{lat['p50']:>8.1f}{lat['p95']:>8.1f}{lat['p99']:>9.1f}"


def print_simulation(results: dict) -> None:
    """Print the two simulation tables."""
    base = results["correctness"][1]
    cfg = base["config"]
    print(f"Simulation (virtual clock, deterministic): {base['intents']:,} transfers at {cfg['rate_per_s']:.0f}/s "
          f"for {cfg['duration_s']:.0f} s from {cfg['tenants']} clients ({cfg['hot_share']:.0%} from one), "
          f"{cfg['shards']} shards.")
    print(f"Failures: {cfg['drop_request']:.0%} of requests and {cfg['drop_response']:.0%} of responses lost, "
          f"{cfg['crash_prob']:.1%} crash before each step, {cfg['rail_slow_prob']:.0%} of rail calls take "
          f"{cfg['rail_slow_ms']:,.0f} ms (server timeout {cfg['rail_timeout_ms']:,.0f} ms, client timeout "
          f"{cfg['client_timeout_ms']:,.0f} ms),")
    print(f"{cfg['abandon_prob']:.0%} of clients never retry, {cfg['offline_prob']:.1%} retry 1 to 15 minutes "
          f"later; lease {cfg['lease_ms']:,.0f} ms, recovery worker every {cfg['worker_every_ms']:,.0f} ms.")
    head = (f"{'configuration':<52}{'done/s':>8}{'gave up':>8}{'errors':>8}{'double':>8}{'stuck':>7}{'replays':>9}"
            f"{'409s':>7}{'tries':>7}{'p50':>8}{'p95':>8}{'p99':>9}{'keys GB/day':>13}")
    print("\n1. With and without idempotency keys (latency in ms, first attempt to definitive answer)\n" + head)
    for r in results["correctness"]:
        print(f"{r['config']['name']:<52}{r['throughput_per_s']:>8,.0f}{r['gave_up']:>8}{r['error_rate']:>8.2%}"
              f"{r['double_effects']:>8}{r['stuck_debited_unsent']:>7}{r['replays']:>9,}{r['conflicts_409']:>7,}"
              f"{r['attempts_per_intent']:>7.2f}{_lat(r)}{r['key_storage_gb_per_day']:>13.2f}")
    head2 = (f"{'configuration':<52}{'done/s':>8}{'gave up':>8}{'errors':>8}{'double':>8}{'busiest':>9}{'tries':>7}"
             f"{'fenced':>8}{'shed':>8}{'p50':>8}{'p95':>8}{'p99':>9}")
    print("\n2. Partitioning: 1,000 transfers/s, one client sends 15% (busiest = shard work per second)\n" + head2)
    for r in results["partitioning"]:
        print(f"{r['config']['name']:<52}{r['throughput_per_s']:>8,.0f}{r['gave_up']:>8,}{r['error_rate']:>8.2%}"
              f"{r['double_effects']:>8}{r['busiest_shard_utilisation']:>9.2f}{r['attempts_per_intent']:>7.2f}{r['fenced_steps']:>8,}"
              f"{r['shed']:>8,}{_lat(r)}")


def _post(conn: http.client.HTTPConnection, client: str, key: str, body: dict, rid: str) -> tuple[int, bytes, dict]:
    conn.request("POST", "/transfers", body=json.dumps(body).encode(),
                 headers={"Content-Type": "application/json", "X-Client-Id": client, "Idempotency-Key": key,
                          "X-Request-ID": rid})
    resp = conn.getresponse()
    return resp.status, resp.read(), {k.lower(): v for k, v in resp.getheaders()}


def _get(conn: http.client.HTTPConnection, path: str, client: str = "") -> tuple[int, bytes]:
    conn.request("GET", path, headers={"X-Client-Id": client} if client else {})
    resp = conn.getresponse()
    return resp.status, resp.read()


def run_http_load(intents: int = 2_000, clients: int = 8, tenants: int = 20, seed: int = 7) -> dict:
    """Drive the real HTTP API with ``clients`` threads; return timings and checked counters."""
    service = TransferService(Cluster(4), ExternalRail(latency_s=0.001), SystemClock(), lease_ms=30_000)
    server = make_server(service)
    serve_in_background(server)
    port = server.server_address[1]
    rng = random.Random(seed)
    names = [f"tenant-{i:02d}" for i in range(tenants)]
    initial = 10**9
    setup = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    for name in names:
        setup.request("PUT", "/accounts/acc-1", body=json.dumps({"balance": initial, "currency": "USD"}).encode(),
                      headers={"Content-Type": "application/json", "X-Client-Id": name})
        resp = setup.getresponse()
        resp.read()
        assert resp.status == 200

    plan: list[list[tuple[str, int]]] = [[] for _ in range(clients)]  # per thread: (kind, intent index)
    work = []
    for i in range(intents):
        body = {"from_account": "acc-1", "to": f"ext-{i:05d}", "amount": 100 + rng.randrange(10_000),
                "currency": "USD", "reference": f"load-{i:05d}"}
        work.append((names[rng.randrange(tenants)], f"load-key-{i:05d}", body))
        owner = i % clients
        plan[owner].append(("original", i))
        if rng.random() < 0.05:
            plan[owner].append(("mismatch", i))
        if rng.random() < 0.30:
            other = (owner + 1 + rng.randrange(clients - 1)) % clients
            # Near the same place in the other thread's list, so many duplicates race the original.
            plan[other].insert(max(0, len(plan[other]) - rng.randrange(3)), ("duplicate", i))
    mismatches = sum(1 for p in plan for kind, _ in p if kind == "mismatch")
    duplicates = sum(1 for p in plan for kind, _ in p if kind == "duplicate")

    latency = Histogram("client_latency_seconds", "client-side latency", window=None)
    lock = threading.Lock()
    seen = {"posts": 0, "201": 0, "replays": 0, "409": 0, "422": 0, "other": [], "bodies": {}, "mismatch_bad": 0}

    def client(index: int) -> None:
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        try:
            for n, (kind, i) in enumerate(plan[index]):
                tenant, key, body = work[i]
                if kind == "mismatch":
                    body = {**body, "amount": body["amount"] + 1}
                for attempt in range(5_000):
                    started = time.perf_counter()
                    status, raw, headers = _post(conn, tenant, key, body, f"load-{index}-{n}-{attempt}")
                    latency.observe(time.perf_counter() - started)
                    with lock:
                        seen["posts"] += 1
                        if status == 409:
                            seen["409"] += 1
                        elif status == 422:
                            seen["422"] += 1
                        elif status == 201:
                            seen["201"] += 1
                            if headers.get("idempotent-replayed") == "true":
                                seen["replays"] += 1
                            first = seen["bodies"].setdefault(key, raw)
                            if first != raw:
                                seen["other"].append(("body differs", key))
                            if kind == "mismatch":
                                seen["mismatch_bad"] += 1
                        else:
                            seen["other"].append((status, raw[:80]))
                    if status != 409:
                        break
                    time.sleep(0.001)
        finally:
            conn.close()

    threads = [threading.Thread(target=client, args=(i,)) for i in range(clients)]
    started = time.perf_counter()
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    wall = time.perf_counter() - started

    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    spent = {name: 0 for name in names}
    for tenant, _, body in work:
        spent[tenant] += body["amount"]
    balances_ok = True
    for name in names:
        status, raw = _get(conn, "/accounts/acc-1", name)
        balances_ok &= status == 200 and json.loads(raw)["balance"] == initial - spent[name]
    _, raw = _get(conn, "/metrics")
    metrics = parse_prometheus_text(raw.decode())
    conn.close()
    server.shutdown()
    server.server_close()

    def m(name: str) -> float:
        return metrics.get(name, 0.0)

    posts_counted = sum(v for k, v in metrics.items() if k.startswith('http_requests_total{method="POST"'))
    report = {
        "intents": intents,
        "clients": clients,
        "tenants": tenants,
        "duplicates": duplicates,
        "mismatches": mismatches,
        "posts": seen["posts"],
        "seen": {k: seen[k] for k in ("201", "replays", "409", "422")},
        "wall_s": wall,
        "req_per_s": seen["posts"] / wall if wall else 0.0,
        "latency_ms": {k: v * 1000 for k, v in latency.percentiles().items()},
        "payouts": len(service.rail.movements),
    }
    report["checks"] = {
        "no unexpected status (only 201, 409, 422) and no differing replay": not seen["other"],
        "every transfer made exactly once (transfers and payouts = intents)":
            service.cluster.count("transfers") == intents and len(service.rail.movements) == intents,
        "every key answered 201 and its replays were byte-identical": len(seen["bodies"]) == intents,
        "every reused key with another body got 422": seen["422"] == mismatches and not seen["mismatch_bad"],
        "balances add up on every account": balances_ok,
        "metrics: replays = replays seen by clients": m("idempotency_replays_total") == seen["replays"],
        "metrics: 409 conflicts = 409s seen":
            m('idempotency_conflicts_total{reason="in_progress"}') == seen["409"],
        "metrics: 422 conflicts = 422s seen":
            m('idempotency_conflicts_total{reason="fingerprint_mismatch"}') == seen["422"],
        "metrics: every POST counted, keys stored = intents":
            posts_counted == seen["posts"] and m("idempotency_keys_stored") == intents,
        "client histogram saw every POST": latency.count == seen["posts"],
    }
    return report


def print_http_run(report: dict) -> None:
    """Print the real-run numbers and the correctness checks."""
    lat, seen = report["latency_ms"], report["seen"]
    print(f"\nReal HTTP run (machine-dependent): {report['intents']:,} transfers, {report['duplicates']:,} duplicates "
          f"from other threads, {report['mismatches']} reused keys with another body; {report['clients']} keep-alive "
          f"clients, {report['tenants']} tenants, in-process server on a free port")
    print(f"  {report['posts']:,} POSTs, {report['req_per_s']:,.0f} req/s, p50 {lat['p50']:.2f} ms, "
          f"p95 {lat['p95']:.2f} ms, p99 {lat['p99']:.2f} ms; {seen['replays']:,} replays, {seen['409']:,} x 409, "
          f"{seen['422']} x 422, {report['payouts']:,} payouts")
    for name, ok in report["checks"].items():
        print(f"  [{'ok' if ok else 'FAIL'}] {name}")


def main() -> int:
    """Run both parts; exit status 1 if a correctness check failed."""
    print_simulation(run_all())
    report = run_http_load()
    print_http_run(report)
    return 0 if all(report["checks"].values()) else 1


if __name__ == "__main__":
    raise SystemExit(main())
