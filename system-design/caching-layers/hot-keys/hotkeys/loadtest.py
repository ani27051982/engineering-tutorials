"""``make load-test``: the deterministic simulation, then a short real HTTP run.

Part 1 prints the two tables of :mod:`hotkeys.simulation` (virtual clock,
same numbers on every machine; the regression suite checks them against
``tests/regression/golden/load_simulation.json``).

Part 2 starts the real HTTP API in this process on a free port (port 0) and
sends a few thousand requests from several client threads over keep-alive
connections: half of the reads go to one celebrity key, the rest to 1,000
other keys, with some writes and likes mixed in. The shards keep their
modelled capacity on the wall clock, so a fast machine can overload the
celebrity's node before the detector reacts (503s are allowed). Timings
depend on the machine, so the run only *checks correctness*: every status
is one the API documents, every value matches its version, every like that
was answered 200 is counted exactly once, and the counters on ``/metrics``
equal what the clients saw.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import random
import threading
import time

from hotkeys.clock import SystemClock
from hotkeys.http_api import make_server, serve_in_background
from hotkeys.metrics import Histogram, parse_prometheus_text
from hotkeys.service import Config, HotKeyService
from hotkeys.simulation import run_all


def _lat(lat: dict) -> str:
    return f"{lat['p50']:>7.2f}{lat['p95']:>8.2f}{lat['p99']:>8.2f}"


def print_simulation(results: dict) -> None:
    """Print the two simulation tables."""
    w = results["workload"]
    print(f"Simulation (virtual clock, deterministic): {w['nodes']} cache nodes of {w['node_capacity_per_s']:,.0f} ops/s "
          f"(queue bounded at 50 ms), {w['app_nodes']} application servers.")
    print(f"Background {w['background_rate_per_s']:,.0f} reads/s, Zipf {w['zipf_s']} over {w['keys']:,} keys (top key "
          f"{w['top_key_rate_per_s']}/s), {w['background_write_share']:.0%} writes. At t = "
          f"{w['celebrity_start_ms'] / 1000:g} s a celebrity key gets {w['celebrity_factor']:g} x the top key = "
          f"{w['celebrity_rate_per_s']:,.0f} reads/s")
    print(f"and {w['celebrity_writes_per_s']:g} writes/s. Hot = above {w['hot_threshold_per_s']:.0f}/s on one node "
          f"(10% sampling, 1 s window). Measured from t = {w['celebrity_start_ms'] / 1000:g} s to "
          f"{w['duration_ms'] / 1000:g} s.")
    head = (f"{'configuration':<38}{'ok/s':>8}{'errors':>8}{'err %':>7}{'detect':>8}{'copies':>7}{'p50':>7}"
            f"{'p95':>8}{'p99':>8}{'stale %':>8}{'stale p99':>10}{'max/mean':>9}{'busiest':>8}")
    print("\n1. Reads with a celebrity key (latency in ms; max/mean and busiest = node load, 1.0 = full)\n" + head)
    for r in results["reads"]:
        det = f"{r['detected_after_ms']:.0f} ms" if r["detected_after_ms"] is not None else "never"
        print(f"{r['name']:<38}{r['throughput_per_s']:>8,.0f}{r['errors']:>8,}{r['error_rate']:>7.2%}{det:>8}"
              f"{r['copies']:>7}{_lat(r['latency_ms'])}{r['stale_share']:>8.2%}{r['stale_ms']['p99']:>10,.1f}"
              f"{r['node_load_per_s']['max_over_mean']:>9.2f}{r['busiest_utilisation']:>8.2f}")
    head2 = (f"{'configuration':<38}{'sent':>8}{'counted':>9}{'lost':>8}{'loss %':>8}{'nodes':>7}{'busiest':>8}"
             f"{'p50':>7}{'p95':>8}{'p99':>8}{'behind':>8}{'max':>7}")
    c0 = results["counter"][0]
    print(f"\n2. A hot write key: 5,000 likes/s for 3 s on one counter, count read 200 times a second "
          f"(aggregate every {c0['aggregate_every_ms']:.0f} ms)\n" + head2)
    for r in results["counter"]:
        print(f"{r['name']:<38}{r['likes_sent']:>8,}{r['likes_counted']:>9,}{r['likes_lost']:>8,}{r['loss_rate']:>8.2%}"
              f"{r['nodes_used']:>7}{r['busiest_utilisation']:>8.2f}{_lat(r['like_latency_ms'])}"
              f"{r['count_behind']['mean']:>8,.0f}{r['count_behind']['max']:>7,}")


def _call(conn: http.client.HTTPConnection, method: str, path: str, rid: str) -> tuple[int, bytes]:
    conn.request(method, path, headers={"X-Request-ID": rid, "Content-Length": "0"})
    resp = conn.getresponse()
    return resp.status, resp.read()


def run_http_load(requests: int = 4_000, clients: int = 8, seed: int = 7) -> dict:
    """Drive the real HTTP API with ``clients`` threads; return timings and checked counters."""
    service = HotKeyService(SystemClock(), Config())
    server = make_server(service)
    serve_in_background(server)
    port = server.server_address[1]
    rng = random.Random(seed)
    plan: list[list[tuple[str, str]]] = [[] for _ in range(clients)]
    for i in range(requests):
        u = rng.random()
        if u < 0.50:
            op = ("GET", "/items/celebrity")
        elif u < 0.90:
            op = ("GET", f"/items/item-{rng.randrange(1_000):04d}")
        elif u < 0.95:
            op = ("PUT", f"/items/item-{rng.randrange(1_000):04d}" if rng.random() < 0.8 else "/items/celebrity")
        else:
            op = ("POST", "/like/celebrity")
        plan[i % clients].append(op)

    latency = Histogram("client_latency_seconds", "client-side latency", window=None)
    lock = threading.Lock()
    seen = {"GET": {}, "PUT": {}, "POST": {}, "bad": [], "likes_ok": 0, "sources": {}}

    def client(index: int) -> None:
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        try:
            for n, (method, path) in enumerate(plan[index]):
                started = time.perf_counter()
                status, raw = _call(conn, method, path, f"load-{index}-{n}")
                latency.observe(time.perf_counter() - started)
                body = json.loads(raw)
                with lock:
                    seen[method][status] = seen[method].get(status, 0) + 1
                    if method == "GET" and status == 200:
                        seen["sources"][body["source"]] = seen["sources"].get(body["source"], 0) + 1
                        if body["value"] != f"{body['key']}:v{body['version']}":
                            seen["bad"].append(("value does not match version", path, body))
                    elif method == "POST" and status == 200:
                        seen["likes_ok"] += 1
                    allowed = {"GET": {200, 503}, "PUT": {200}, "POST": {200, 503}}[method]
                    if status not in allowed:
                        seen["bad"].append((status, path, raw[:80]))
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
    _, raw_hot = _call(conn, "GET", "/hot", "load-hot")
    _, raw = _call(conn, "GET", "/metrics", "load-metrics")
    metrics = parse_prometheus_text(raw.decode())
    conn.close()
    server.shutdown()
    server.server_close()

    def counted(method: str, route: str, status: int) -> float:
        return metrics.get(f'http_requests_total{{method="{method}",route="{route}",status="{status}"}}', 0.0)

    gets = sum(seen["GET"].values())
    reads_counted = sum(v for k, v in metrics.items() if k.startswith("cache_reads_total"))
    hot = json.loads(raw_hot)
    report = {
        "requests": requests, "clients": clients, "wall_s": wall, "req_per_s": requests / wall if wall else 0.0,
        "latency_ms": {k: v * 1000 for k, v in latency.percentiles().items()},
        "statuses": {m: dict(sorted(seen[m].items())) for m in ("GET", "PUT", "POST")},
        "sources": dict(sorted(seen["sources"].items())), "likes_ok": seen["likes_ok"],
        "hot": [h["key"] for h in hot["hot"]], "celebrity_copies": service.splitter.copies("celebrity"),
    }
    report["checks"] = {
        "only documented statuses (GET 200/503, PUT 200, POST 200/503), every value matches its version":
            not seen["bad"],
        "every like answered 200 is counted exactly once": service.likes_exact("celebrity") == seen["likes_ok"],
        "metrics: every request counted under its route and status": all(
            counted(m, route, s) == n for m, route in (("GET", "/items/{key}"), ("PUT", "/items/{key}"),
                                                        ("POST", "/like/{key}"))
            for s, n in seen[m].items()),
        "metrics: cache_reads_total adds up to the GETs sent": reads_counted == gets,
        "metrics: shed reads = 503s seen": metrics.get('hotkey_events_total{event="overloaded"}', 0.0)
        == seen["GET"].get(503, 0),
        "client histogram saw every request": latency.count == requests,
    }
    return report


def print_http_run(report: dict) -> None:
    """Print the real-run numbers and the correctness checks."""
    lat, st = report["latency_ms"], report["statuses"]
    print(f"\nReal HTTP run (machine-dependent): {report['requests']:,} requests from {report['clients']} keep-alive "
          f"clients, in-process server on a free port")
    print(f"  {report['req_per_s']:,.0f} req/s, p50 {lat['p50']:.2f} ms, p95 {lat['p95']:.2f} ms, p99 {lat['p99']:.2f} ms;"
          f" GET {st['GET']}, PUT {st['PUT']}, POST {st['POST']}")
    print(f"  reads served from {report['sources']}; hot keys {report['hot']}, celebrity copies "
          f"{report['celebrity_copies']}")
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
