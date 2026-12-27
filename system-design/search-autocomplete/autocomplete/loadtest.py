"""``make load-test``: the deterministic simulation, then a short real HTTP run.

Part 1 prints the tables of :mod:`autocomplete.simulation` (virtual clock,
same numbers on every machine; the regression suite checks them against
``tests/regression/golden/load_simulation.json``).

Part 2 starts the real HTTP API in this process on a free port (port 0),
serving :class:`~autocomplete.scaled.ScaledAutocomplete` (4 shards x 2
replicas, edge cache, trending, blocklist, history), then sends a few
thousand requests from several client threads over keep-alive connections:
keystrokes of popular queries (``GET /suggest``), some of them for a user
(with that user's signed token), submitted searches (``POST /queries``), and one ``POST /rebuild`` in the
middle, so a blue-green flip happens under load. It prints requests per
second and p50/p95/p99. Those timings depend on the machine, so the run only
*checks correctness*:

* every request succeeded and the counters on ``/metrics`` add up;
* every answer equals what its snapshot version answers (no torn reads
  during the flip, and edge-cached answers carry the version they came from);
* each client saw versions only go up;
* read-your-writes: right after a user's search, that user's next keystroke
  shows it as a history suggestion.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import random
import threading
import time
import urllib.parse

from autocomplete.aggregation import DAY_MS
from autocomplete.clock import FakeClock
from autocomplete.cluster import ServingCluster
from autocomplete.http_api import make_server, serve_in_background
from autocomplete.identity import UserTokens
from autocomplete.metrics import Histogram, parse_prometheus_text
from autocomplete.scaled import ScaledAutocomplete
from autocomplete.simulation import run_all
from autocomplete.workload import DAY0_MS, VOCABULARY, keystroke_stream, query_log


def print_simulation(results: dict) -> None:
    """Print the simulation tables."""
    w = results["workload"]
    print(f"Simulation (virtual clock, deterministic): {w['searches_per_s']:.0f} searches/s "
          f"({', '.join(f'{v}% {k}' for k, v in w['kinds_pct'].items())}), {w['keystrokes']:,} keystrokes -> "
          f"{w['requests']:,} requests ({w['requests_per_search']} per search after debounce),")
    print(f"index of {w['index_queries']} queries, {w['duration_s']:.0f} s measured after {w['warmup_s']:.0f} s "
          f"of warm-up; one replica of the busiest shard pauses 100 ms every 2 s.")
    head = (f"{'configuration':<34}{'edge hit':>9}{'origin/s':>9}{'shard qps max/mean':>19}{'util':>6}"
            f"{'p50':>7}{'p95':>7}{'p99':>7}{'p99.9':>7}{'origin p99':>11}{'hedged':>8}")
    print("\n1. Latency (ms, end to end as the user sees it; origin p99 = router + shards)\n" + head)
    for r in results["latency"]:
        lat, o = r["latency_ms"], r["origin_latency_ms"]
        print(f"{r['config']['name']:<34}{r['edge_hit_ratio']:>9.1%}{r['origin_per_s']:>9,}"
              f"{r['shard_qps_max']:>12,} / {r['shard_qps_mean']:<4,}{r['replica_util_max']:>6.2f}"
              f"{lat['p50']:>7.1f}{lat['p95']:>7.1f}{lat['p99']:>7.1f}{lat['p999']:>7.1f}{o['p99']:>11.1f}"
              f"{r['hedged_pct']:>7.1f}%")
    print("\n2. Client: requests per search\n" + f"{'policy':<30}{'requests':>10}{'per search':>12}")
    for r in results["client"]:
        print(f"{r['policy']:<30}{r['requests']:>10,}{r['per_search']:>12.2f}")
    part = results["partitioning"]
    print(f"\n3. Partitioning: exact lookups per second per range at the origin (after the edge cache); "
          f"first letters of requests: 'a' {part['first_letter_share_pct']['a']}% vs 'x' {part['first_letter_share_pct']['x']}%, "
          f"'w' {part['first_letter_share_pct']['w']}%")
    order = ["equal letters", "balanced by score", "balanced by traffic"]
    for shards, layouts in sorted(part["layouts"].items(), key=lambda kv: int(kv[0])):  # JSON keys are text
        for name, lay in sorted(layouts.items(), key=lambda kv: order.index(kv[0]) if kv[0] in order else 9):
            qps = lay["qps"] if len(lay["qps"]) <= 4 else f"max {max(lay['qps'])}, min {min(lay['qps'])}"
            print(f"  {shards:>2} shards, {name:<20} skew {lay['skew_x100'] / 100:.2f}  scatter "
                  f"{lay['scatter_pct']:>4}%  qps {qps}  replicas {lay['replicas']}")
    print("\n4. Freshness: seconds from the start of a burst until its query is suggested, by prefix length\n"
          f"{'configuration':<42}{'1 char':>8}{'2':>8}{'3':>8}{'4+':>8}{'shown':>8}")
    for r in results["freshness"]:
        f = r["first_seen_s"]
        cells = "".join(f"{('-' if f[k] is None else f'{f[k]:,.0f}'):>8}" for k in ("1", "2", "3", "4+"))
        print(f"{r['config']['name']:<42}{cells}{r['shown_pct']:>7.1f}%")


def _get(conn: http.client.HTTPConnection, path: str, rid: str, token: str | None = None) -> tuple[int, dict]:
    auth = {"Authorization": f"Bearer {token}"} if token else {}
    conn.request("GET", path, headers={"X-Request-ID": rid, **auth})
    resp = conn.getresponse()
    return resp.status, json.loads(resp.read())


def _post(conn: http.client.HTTPConnection, path: str, body: dict | None, rid: str,
          token: str | None = None) -> tuple[int, dict]:
    auth = {"Authorization": f"Bearer {token}"} if token else {}
    conn.request("POST", path, body=json.dumps(body or {}).encode(),
                 headers={"Content-Type": "application/json", "X-Request-ID": rid, **auth})
    resp = conn.getresponse()
    return resp.status, json.loads(resp.read())


def run_http_load(total: int = 3_000, clients: int = 8, seed: int = 7) -> dict:
    """Drive the real HTTP API with ``clients`` threads; return timings and checked counters."""
    clock = FakeClock(DAY0_MS + 7 * DAY_MS - 60_000)  # fixed: TTLs and trending buckets do not move mid-run
    service = ScaledAutocomplete(clock, shards=4, replicas_per_shard=2)
    service.ingest(query_log())
    service.rebuild()
    tokens = UserTokens.random()
    server = make_server(service, tokens=tokens)
    serve_in_background(server)
    port = server.server_address[1]
    prefixes = keystroke_stream(seed, total)
    per_client = [total // clients + (1 if i < total % clients else 0) for i in range(clients)]
    latency = Histogram("client_latency_seconds", "client-side latency", window=None)
    lock = threading.Lock()
    statuses: dict[int, int] = {}
    kinds = {"suggest": 0, "search": 0, "rebuild": 0}
    answers: list[tuple[str, int, list[str]]] = []
    problems: list[str] = []
    rebuild_at = total // 2
    done = [0]
    stale = [0]  # edge cache hits that answered from an older version

    def client(index: int, count: int) -> None:
        rng = random.Random(seed + 100 + index)
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        last_version = 0
        user = f"client{index}"
        token = tokens.issue(user)
        pending_ryw: str | None = None
        try:
            for n in range(count):
                rid = f"load-{index}-{n}"
                with lock:
                    done[0] += 1
                    do_rebuild = done[0] == rebuild_at
                started = time.perf_counter()
                if do_rebuild:
                    clock.advance(1)
                    kind, (status, body) = "rebuild", _post(conn, "/rebuild", None, rid)
                elif pending_ryw is not None:
                    q = pending_ryw
                    kind = "suggest"
                    status, body = _get(conn, "/suggest?" + urllib.parse.urlencode({"q": q[:2], "user": user}), rid,
                                        token)
                    if not any(r["query"] == q and r["source"] == "history" for r in body.get("suggestions", [])):
                        with lock:
                            problems.append(f"{user} did not see its own search {q!r}")
                    pending_ryw = None
                elif rng.random() < 0.1:
                    kind = "search"
                    q = rng.choice(VOCABULARY)
                    status, body = _post(conn, "/queries", {"query": q, "user": user}, rid, token)
                    pending_ryw = q  # the very next keystroke of this user must show it
                else:
                    kind = "suggest"
                    p = prefixes[(index * 7919 + n) % len(prefixes)]
                    status, body = _get(conn, "/suggest?" + urllib.parse.urlencode({"q": p}), rid)
                    with lock:
                        answers.append((p, body.get("version", -1), [r["query"] for r in body.get("suggestions", [])]))
                latency.observe(time.perf_counter() - started)
                if kind == "suggest":
                    # Monotonic reads hold for answers from the origin. An answer from the
                    # edge cache may be one TTL old: bounded staleness, by design.
                    if body.get("version", 0) < last_version and body.get("cache") != "hit":
                        with lock:
                            problems.append(f"{user} saw version {body['version']} after {last_version}")
                    if body.get("cache") != "hit":
                        last_version = max(last_version, body.get("version", 0))
                    else:
                        with lock:
                            stale[0] += body.get("version", 0) < service.cluster.serving.version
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
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    conn.request("GET", "/metrics")
    metrics = parse_prometheus_text(conn.getresponse().read().decode())
    conn.close()
    server.shutdown()
    server.server_close()

    # Every global answer must be exactly what its version's index answers.
    expected: dict[int, ServingCluster] = {}
    for v in service.store.versions():
        cluster = ServingCluster(4)
        cluster.deploy(service.store.get(v), check=False)
        expected[v] = cluster
    wrong = 0
    for p, version, got in answers:
        want = [s.query for s in expected[version].suggest(p, 5).suggestions] if version in expected else None
        want = [q for q in (want or []) if not service.blocklist.blocks(q)]
        wrong += got != want

    def m(name: str) -> float:
        return metrics.get(name, 0.0)

    def total_of(prefix: str) -> float:
        return sum(v for k, v in metrics.items() if k.startswith(prefix))

    report = {
        "requests": total,
        "clients": clients,
        "kinds": kinds,
        "statuses": statuses,
        "wall_s": wall,
        "req_per_s": total / wall if wall else 0.0,
        "latency_ms": {k: v * 1000 for k, v in latency.percentiles().items()},
        "versions_seen": sorted({v for _, v, _ in answers}),
        "edge_hits": m('suggest_requests_total{cache="hit"}'),
        "stale_edge_hits": stale[0],
        "problems": problems[:5],
    }
    report["checks"] = {
        "every request succeeded (200 or 202)": statuses == {200: kinds["suggest"] + kinds["rebuild"],
                                                             202: kinds["search"]},
        "server counted every request": total_of("http_requests_total{") == total,
        "server counted every suggest": total_of("suggest_requests_total{") == kinds["suggest"],
        "every answer matches its snapshot version": wrong == 0 and len(answers) > 0,
        "the rebuild flipped to version 2 under load": m("index_version") == 2 and kinds["rebuild"] == 1,
        "versions only went up for each client (origin answers)": not any("saw version" in p for p in problems),
        "read-your-writes for each user's history": not any("own search" in p for p in problems),
        "histogram saw every request": latency.count == total,
    }
    return report


def print_http_run(report: dict) -> None:
    """Print the real-run numbers and the correctness checks."""
    lat = report["latency_ms"]
    k = report["kinds"]
    print(f"\nReal HTTP run (machine-dependent): {report['requests']:,} requests ({k['suggest']:,} keystrokes, "
          f"{k['search']:,} searches, {k['rebuild']} rebuild) from {report['clients']} keep-alive clients, "
          "in-process server on a free port")
    print(f"  {report['req_per_s']:,.0f} req/s, p50 {lat['p50']:.2f} ms, p95 {lat['p95']:.2f} ms, "
          f"p99 {lat['p99']:.2f} ms; versions seen {report['versions_seen']}, "
          f"{report['edge_hits']:,.0f} edge cache hits ({report['stale_edge_hits']:,} from the older version "
          "after the flip, within their TTL)")
    for name, ok in report["checks"].items():
        print(f"  [{'ok' if ok else 'FAIL'}] {name}")
    for p in report["problems"]:
        print(f"  problem: {p}")


def main() -> int:
    """Run both parts; exit status 1 if a correctness check failed."""
    print_simulation(run_all())
    report = run_http_load()
    print_http_run(report)
    return 0 if all(report["checks"].values()) else 1


if __name__ == "__main__":
    raise SystemExit(main())
