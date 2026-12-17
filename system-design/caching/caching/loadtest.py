"""``make load-test``: the deterministic simulation, then a short real HTTP run.

Part 1 prints the tables of :mod:`caching.simulation` (virtual clock, same
numbers on every machine; the regression suite checks them against
``tests/regression/golden/load_simulation.json``).

Part 2 starts the real HTTP service in this process on a free port (port 0),
sends a few thousand requests from several client threads over keep-alive
connections and prints requests per second and p50/p95/p99. Those timings
depend on the machine, so the run only *checks correctness*: every request
answered 200, and the counters on ``/metrics`` add up (requests, lookups,
database reads).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import threading
import time

from caching.http_service import ProductCatalogService, make_server, serve_in_background
from caching.metrics import Histogram, parse_prometheus_text
from caching.simulation import run_all
from caching.ttl import TTLCache
from caching.workload import ZipfKeys
from caching.write_policies import FakeDatabase


def _fmt_ms(v: float) -> str:
    return f"{v:.2f}"


def print_simulation(results: dict) -> None:
    """Print the three simulation tables."""
    head = f"{'configuration':<48}{'hit':>7}{'DB q/s':>9}{'DB busy':>9}{'errors':>8}{'served/s':>10}" \
           f"{'p50 ms':>9}{'p95 ms':>9}{'p99 ms':>9}"

    def row(r: dict) -> str:
        lat = r["latency_ms"]
        return (f"{r['config']['name']:<48}{r['hit_ratio']:>7.1%}{r['db_qps']:>9,}{r['db_utilization']:>9.0%}"
                f"{r['error_rate']:>8.1%}{r['served_per_s']:>10,}"
                f"{_fmt_ms(lat['p50']):>9}{_fmt_ms(lat['p95']):>9}{_fmt_ms(lat['p99']):>9}")

    first = results["policy_and_size"][0]["config"]
    print("Simulation (virtual clock, deterministic): "
          f"{first['qps']:,.0f} req/s Poisson, Zipf s={first['zipf_s']} over {first['keys']:,} keys, "
          f"{first['duration_s']:.0f} s measured after a {first['warmup_s']:.0f} s warm-up;")
    print(f"database: {first['db_connections']} connections, ~{first['db_base_ms'] + first['db_extra_ms']:.1f} ms "
          f"per query, sheds queries that wait > {first['db_queue_timeout_ms']:.0f} ms.")
    print("\n1. Policy and size\n" + head)
    for r in results["policy_and_size"]:
        print(row(r))
    nl = results["node_loss"]
    print(f"\n2. Node loss: {nl['config']['name']} (node {nl['failed_node']} crashes)\n" + head)
    print(row(nl))
    print(f"   {'window':<10}{'hit':>8}{'DB q/s':>9}")
    for w in nl["windows"]:
        print(f"   {w['start_s']:<10.2f}{w['hit_ratio']:>8.1%}{w['db_qps']:>9,}")
    print("\n3. Database failures and retries\n" + head)
    for r in results["failures"]:
        print(row(r))


def run_http_load(total: int = 3000, clients: int = 8, products: int = 1000, seed: int = 7) -> dict:
    """Drive the real HTTP service with ``clients`` threads; return timings and checked counters."""
    db = FakeDatabase({f"p{i}": f"product {i}" for i in range(products)})
    service = ProductCatalogService(db, TTLCache(ttl=60, max_entries=products // 2))
    server = make_server(service)
    serve_in_background(server)
    port = server.server_address[1]
    latency = Histogram("client_latency_seconds", "client-side latency", window=None)
    statuses: dict[int, int] = {}
    lock = threading.Lock()
    per_client = [total // clients + (1 if i < total % clients else 0) for i in range(clients)]

    def client(index: int, count: int) -> None:
        keys = ZipfKeys(products, 0.99, seed=seed + index, prefix="p")
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        try:
            for n in range(count):
                started = time.perf_counter()
                conn.request("GET", f"/products/{keys.next()}", headers={"X-Request-ID": f"load-{index}-{n}"})
                resp = conn.getresponse()
                resp.read()
                elapsed = time.perf_counter() - started
                latency.observe(elapsed)
                with lock:
                    statuses[resp.status] = statuses.get(resp.status, 0) + 1
        finally:
            conn.close()

    threads = [threading.Thread(target=client, args=(i, n)) for i, n in enumerate(per_client)]
    started = time.perf_counter()
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    wall = time.perf_counter() - started

    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    conn.request("GET", "/metrics")
    metrics = parse_prometheus_text(conn.getresponse().read().decode())
    conn.close()
    server.shutdown()
    server.server_close()

    def total_of(prefix: str) -> float:
        return sum(v for k, v in metrics.items() if k.startswith(prefix))

    lookups = {r: metrics.get(f'cache_lookups_total{{result="{r}"}}', 0.0) for r in ("hit", "load", "shared")}
    report = {
        "requests": total,
        "clients": clients,
        "statuses": statuses,
        "wall_s": wall,
        "req_per_s": total / wall if wall else 0.0,
        "latency_ms": {k: v * 1000 for k, v in latency.percentiles().items()},
        "lookups": lookups,
        "hit_ratio": lookups["hit"] / total if total else 0.0,
        "db_reads": metrics.get("db_reads_total", 0.0),
        "served_product_requests": metrics.get(
            'http_requests_total{method="GET",route="/products/{id}",status="200"}', 0.0),
    }
    # Correctness only, never speed.
    checks = {
        "every request answered 200": statuses == {200: total},
        "server counted every request": report["served_product_requests"] == total,
        "lookups add up to requests": sum(lookups.values()) == total,
        "one database read per load": report["db_reads"] == lookups["load"],
        "histogram saw every request": latency.count == total,
        "no failed requests on the server": total_of("db_errors_total") == 0,
    }
    report["checks"] = checks
    return report


def print_http_run(report: dict) -> None:
    """Print the real-run numbers and the correctness checks."""
    lat = report["latency_ms"]
    print(f"\nReal HTTP run (machine-dependent): {report['requests']:,} GET requests from "
          f"{report['clients']} keep-alive clients to an in-process server on a free port")
    print(f"  {report['req_per_s']:,.0f} req/s, p50 {lat['p50']:.2f} ms, p95 {lat['p95']:.2f} ms, "
          f"p99 {lat['p99']:.2f} ms, hit ratio {report['hit_ratio']:.1%}, "
          f"{report['db_reads']:.0f} database reads")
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
