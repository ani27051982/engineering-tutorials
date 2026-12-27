"""``make load-test``: the deterministic simulation, then a short real HTTP run.

Part 1 prints the tables of :mod:`newsfeed.simulation` (virtual clock, same
numbers on every machine; the regression suite checks them against
``tests/regression/golden/load_simulation.json``).

Part 2 starts the real HTTP API in this process on a free port (port 0),
with the scaled fan-out and its workers on a background thread, builds a
follow graph over HTTP, then sends a few thousand requests (posts and feed
reads) from several client threads over keep-alive connections and prints
requests per second and p50/p95/p99. Those timings depend on the machine, so
the run only *checks correctness*: every request succeeded, the counters on
``/metrics`` add up, the fan-out queue drains, and once it has drained every
feed equals what a pull over the post store returns (eventual consistency
converged).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import random
import threading
import time

from newsfeed.fanout_read import PullFeed
from newsfeed.http_api import make_server, serve_in_background
from newsfeed.metrics import Histogram, parse_prometheus_text
from newsfeed.service import NewsFeedService, scaled_fanout
from newsfeed.simulation import run_all


def _lat(r: dict, key: str = "read_latency_ms") -> str:
    lat = r[key]
    return f"{lat['p50']:>8.1f}{lat['p95']:>8.1f}{lat['p99']:>8.1f}"


def print_simulation(results: dict) -> None:
    """Print the three simulation tables."""
    w = results["workload"]
    base = results["strategies"][-1]
    cfg = base["config"]
    print(f"Simulation (virtual clock, deterministic): {w['users']:,} users, {w['edges']:,} follow edges "
          f"(power law: max {w['max_followers']:,} followers, median {w['median_followers']}), "
          f"{w['posts_per_s']:.0f} posts/s and {w['reads_per_s']:.0f} feed reads/s,")
    print(f"{cfg['duration_s']:.0f} s measured after {cfg['warmup_s']:.0f} s of warm-up; {cfg['shards']} timeline "
          f"shards, {cfg['partitions']} queue partitions, {cfg['workers']} fan-out workers; hybrid threshold "
          f"{base['threshold']:,} followers (measured cost minimum).")

    head = (f"{'configuration':<46}{'writes/s':>10}{'read p50':>9}{'p95':>8}{'p99':>8}{'lag p95':>9}{'p99':>8}"
            f"{'MB':>7}{'store rd/s':>11}")

    def row(r: dict) -> str:
        lag = r["freshness_lag_ms"]
        return (f"{r['config']['name']:<46}{r['cache_writes_per_s']:>10,}{_lat(r)}{lag['p95']:>9.1f}"
                f"{lag['p99']:>8.1f}{r['timeline_memory_mb']:>7.2f}{r['store_reads_per_s']:>11,}")

    print("\n1. Push vs pull vs hybrid (latencies in ms; lag = publish to visible, per follower)\n" + head)
    for r in results["strategies"]:
        print(row(r))
    print("\n2. Operating the hybrid\n" + head + f"{'misses':>8}{'spilled':>8}")
    for r in results["operations"]:
        print(row(r) + f"{r['cache_misses']:>8,}{r['spilled_authors']:>8}")
    hot = results["operations"][-1]
    if hot["pulled_timeline_reads"]:
        print(f"   spilled = authors moved to the pull path; hot cache: the most-read author costs the store "
              f"{hot['hottest_author_reads_per_s']} reads/s (was {base['hottest_author_reads_per_s']}); "
              f"{hot['hot_cache_stale_reads']:,} of {hot['pulled_timeline_reads']:,} pulled reads missed a newer post")
    head3 = f"{'configuration':<52}{'served/s':>9}{'errors':>8}{'read p50':>9}{'p95':>8}{'p99':>8}{'degraded':>10}"
    print("\n3. Slow ranking features: deadline, recency fallback, circuit breaker\n" + head3)
    for r in results["degradation"]:
        print(f"{r['config']['name']:<52}{r['served_per_s']:>9,}{r['error_rate']:>8.1%}{_lat(r)}"
              f"{r['degraded_rate']:>10.1%}")


def _request(conn: http.client.HTTPConnection, method: str, path: str, body=None, rid: str = "") -> tuple[int, dict]:
    data = json.dumps(body).encode() if body is not None else None
    headers = {"Content-Type": "application/json", "X-Request-ID": rid} if rid else {"Content-Type": "application/json"}
    conn.request(method, path, body=data, headers=headers)
    resp = conn.getresponse()
    raw = resp.read()
    return resp.status, (json.loads(raw) if raw and resp.getheader("Content-Type", "").startswith("application/json")
                         else {})


def run_http_load(total: int = 3_000, clients: int = 8, users: int = 200, seed: int = 7) -> dict:
    """Drive the real HTTP API with ``clients`` threads; return timings and checked counters."""
    service = NewsFeedService(
        fanout_factory=scaled_fanout(celebrity_threshold=100, shards=4, partitions=8, batch_size=50),
        auto_drain=False,
    )
    service.start_workers(interval_s=0.005)
    server = make_server(service)
    serve_in_background(server)
    port = server.server_address[1]
    names = [f"u{i:03d}" for i in range(users)]

    # Setup over HTTP: everyone follows u000 (it crosses the threshold and is pulled) and 10 others.
    rng = random.Random(seed)
    setup = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    follows = 0
    for i, name in enumerate(names):
        for other in ["u000", *rng.sample(names, 10)]:
            if other != name:
                status, _ = _request(setup, "PUT", f"/follows/{name}/{other}")
                assert status == 200
                follows += 1
    setup.close()

    latency = Histogram("client_latency_seconds", "client-side latency", window=None)
    statuses: dict[int, int] = {}
    kinds = {"post": 0, "feed": 0}
    lock = threading.Lock()
    per_client = [total // clients + (1 if i < total % clients else 0) for i in range(clients)]

    def client(index: int, count: int) -> None:
        crng = random.Random(seed + 100 + index)
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        try:
            for n in range(count):
                user = names[min(len(names) - 1, int(crng.paretovariate(1.2)) - 1)] if crng.random() < 0.5 \
                    else crng.choice(names)
                kind = "post" if crng.random() < 0.2 else "feed"
                started = time.perf_counter()
                if kind == "post":
                    status, _ = _request(conn, "POST", "/posts", {"author": user, "text": f"post {index}-{n}"},
                                         f"load-{index}-{n}")
                else:
                    status, _ = _request(conn, "GET", f"/feed/{user}?limit=20", rid=f"load-{index}-{n}")
                latency.observe(time.perf_counter() - started)
                with lock:
                    statuses[status] = statuses.get(status, 0) + 1
                    kinds[kind] += 1
        finally:
            conn.close()

    threads = [threading.Thread(target=client, args=(i, n)) for i, n in enumerate(per_client)]
    started = time.perf_counter()
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    wall = time.perf_counter() - started

    # Wait for the background workers to drain the fan-out queue (eventual consistency converges).
    deadline = time.monotonic() + 30
    while service.stats().get("queue_depth", 0) and time.monotonic() < deadline:
        time.sleep(0.01)
    service.stop_workers()
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    conn.request("GET", "/metrics")
    metrics = parse_prometheus_text(conn.getresponse().read().decode())
    conn.close()
    server.shutdown()
    server.server_close()

    with service._lock:
        fanout = service.fanout
        pull = PullFeed(service.store, service.graph)
        converged = all([p.post_id for p in fanout.read(u, 20)] == [p.post_id for p in pull.read(u, 20)]
                        for u in names)
        queue = fanout.queue.stats

    def m(name: str) -> float:
        return metrics.get(name, 0.0)

    report = {
        "requests": total,
        "clients": clients,
        "users": users,
        "follows": follows,
        "statuses": statuses,
        "kinds": kinds,
        "wall_s": wall,
        "req_per_s": total / wall if wall else 0.0,
        "latency_ms": {k: v * 1000 for k, v in latency.percentiles().items()},
        "fanout_tasks": queue.enqueued,
        "cache_writes": m("fanout_cache_writes_total"),
    }
    checks = {
        "every request succeeded (201 or 200)": statuses == {201: kinds["post"], 200: kinds["feed"]},
        "server counted every post": m("posts_published_total") == kinds["post"],
        "server counted every feed page": sum(v for k, v in metrics.items()
                                              if k.startswith("feed_reads_total")) == kinds["feed"],
        "server counted every request": sum(v for k, v in metrics.items()
                                            if k.startswith("http_requests_total{")) == total + follows,
        "fan-out queue drained": m("fanout_queue_depth") == 0 and queue.acked == queue.enqueued,
        "no fan-out task rejected": m("fanout_tasks_rejected_total") == 0,
        "feeds converged to the pull result": converged,
        "histogram saw every request": latency.count == total,
    }
    report["checks"] = checks
    return report


def print_http_run(report: dict) -> None:
    """Print the real-run numbers and the correctness checks."""
    lat = report["latency_ms"]
    print(f"\nReal HTTP run (machine-dependent): {report['requests']:,} requests ({report['kinds']['post']:,} posts, "
          f"{report['kinds']['feed']:,} feed reads) from {report['clients']} keep-alive clients, {report['users']} "
          f"users, {report['follows']:,} follows, in-process server on a free port")
    print(f"  {report['req_per_s']:,.0f} req/s, p50 {lat['p50']:.2f} ms, p95 {lat['p95']:.2f} ms, "
          f"p99 {lat['p99']:.2f} ms; {report['fanout_tasks']:,} fan-out tasks, "
          f"{report['cache_writes']:,.0f} timeline writes")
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
