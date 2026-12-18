"""``make load-test``: the deterministic simulation, then a short real HTTP run.

Part 1 prints the two tables of :mod:`stores.simulation` (virtual clock,
same numbers on every machine; the regression suite checks them against
``tests/regression/golden/load_simulation.json``).

Part 2 starts the real HTTP API in this process on a free port (port 0) and
sends a few thousand requests from several client threads over keep-alive
connections: batches of samples (each client owns its series; some batches
are sent twice on purpose, as a retry would), instant queries, documents
(each carrying a marker word), searches and real-time gets. Timings depend
on the machine, so the run only *checks correctness*: every status is one the
API documents, every sample was accepted once and every retried sample was
counted as a duplicate, a query counts exactly the samples that were sent,
after a refresh a search finds exactly the documents that were created, and
the counters on ``/metrics`` equal what the clients saw.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import random
import threading
import time
from urllib.parse import quote

from stores.clock import SystemClock
from stores.http_api import make_server, serve_in_background
from stores.metrics import Histogram, parse_prometheus_text
from stores.service import Config, StoresService
from stores.simulation import run_all


def _lat(lat: dict) -> str:
    return f"{lat['p50']:>7.2f}{lat['p95']:>8.2f}{lat['p99']:>8.2f}"


def print_simulation(results: dict) -> None:
    """Print the two simulation tables."""
    w = results["metrics_workload"]
    print(f"Simulation (virtual clock, deterministic). Metrics: {w['series']:,} series ({w['metrics']} metrics x "
          f"{w['services']} services x {w['pods_per_service']} pods) scraped every {w['interval_ms'] // 1000} s "
          f"into {w['shards']} TSDB shards by series hash,")
    print(f"for {w['duration_ms'] // 1000} s. At t = {w['explosion_at_ms'] // 1000} s a deploy adds user_id to "
          f"http_requests_total: {w['new_user_series']:,} new series every scrape, and old ones keep being scraped. "
          f"Query limit {w['max_query_series']:,} series.")
    head = (f"{'phase':<44}{'points/s':>9}{'refused/s':>10}{'series':>9}{'head MB':>8}{'B/series':>9}"
            f"{'B/point':>8}{'marginal':>9}{'p50':>7}{'p95':>8}{'p99':>8}{'refused q':>10}{'series/q':>9}")
    print("\n1. Metrics ingestion and dashboard queries (query latency in ms, modelled from the work each shard did)\n"
          + head)
    for r in results["metrics"]:
        print(f"{r['phase']:<44}{r['ingest_points_per_s']:>9,}{r['refused_points_per_s']:>10,}{r['active_series']:>9,}"
              f"{r['head_memory_mb']:>8.1f}{r['bytes_per_series']:>9,}{r['bytes_per_point']:>8.2f}"
              f"{r['marginal_bytes_per_point']:>9.2f}{_lat(r['query_ms'])}"
              f"{str(r['queries_refused']) + '/' + str(r['queries']):>10}{r['series_read_per_query']:>9,}")
    sw = results["search_workload"]
    print(f"\n2. Search: {sw['preload_docs']:,} documents bulk loaded, then {sw['docs_per_s']:,.0f} documents/s and "
          f"{sw['queries_per_s']:,.0f} searches/s for {sw['duration_ms'] // 1000} s, {sw['replicas']} replica per shard "
          f"(latency in ms: slowest shard + merge; lag = until every copy can return the document)")
    head2 = (f"{'configuration':<26}{'docs/s':>7}{'lag mean':>9}{'lag p99':>8}{'p50':>7}{'p95':>8}{'p99':>8}"
             f"{'>50 ms':>7}{'requests/q':>11}{'postings/q':>11}{'refresh/s':>10}{'segs/shard':>11}{'merges':>7}")
    print(head2)
    for r in results["search"]:
        lag = r["freshness_lag_ms"]
        print(f"{r['name']:<26}{r['docs_indexed_per_s']:>7,}{lag['mean']:>9,}{lag['p99']:>8,}{_lat(r['query_ms'])}"
              f"{r['queries_over_50ms']:>7}{r['shard_requests_per_query']:>11.1f}{r['postings_per_query']:>11,}"
              f"{r['refreshes_per_s']:>10.1f}{r['segments_per_shard']:>11.1f}{r['merges']:>7}")


def _call(conn: http.client.HTTPConnection, method: str, path: str, rid: str, body: dict | None = None):
    raw = json.dumps(body).encode() if body is not None else b""
    conn.request(method, path, body=raw, headers={"X-Request-ID": rid, "Content-Length": str(len(raw)),
                                                  "Content-Type": "application/json"})
    resp = conn.getresponse()
    return resp.status, resp.read()


def run_http_load(requests: int = 3_000, clients: int = 8, seed: int = 7) -> dict:
    """Drive the real HTTP API with ``clients`` threads; return timings and checked counters."""
    service = StoresService(SystemClock(), Config())
    server = make_server(service)
    serve_in_background(server)
    port = server.server_address[1]
    base_t = int(time.time() * 1000) - 30 * 60_000
    rng = random.Random(seed)
    plan: list[list[tuple]] = [[] for _ in range(clients)]
    for i in range(requests):
        u = rng.random()
        c = i % clients
        if u < 0.35:
            plan[c].append(("write",))
        elif u < 0.45:
            plan[c].append(("query",))
        elif u < 0.75:
            plan[c].append(("doc",))
        elif u < 0.90:
            plan[c].append(("search",))
        else:
            plan[c].append(("get",))

    latency = Histogram("client_latency_seconds", "client-side latency", window=None)
    lock = threading.Lock()
    seen = {"status": {}, "bad": [], "sent": 0, "dups_sent": 0, "accepted": 0, "duplicates": 0, "docs": [],
            "found_gets": 0, "gets": 0}

    def client(index: int) -> None:
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=20)
        crng = random.Random(seed * 100 + index)
        next_t = {k: base_t for k in range(4)}
        last_batch = None
        my_docs: list[str] = []
        try:
            for n, (op,) in enumerate(plan[index]):
                rid = f"load-{index}-{n}"
                started = time.perf_counter()
                route, allowed = op, {200}
                if op == "write":
                    if last_batch is not None and crng.random() < 0.2:
                        body, dups = last_batch, sum(len(s["samples"]) for s in last_batch["series"])
                    else:
                        series = []
                        for k in crng.sample(range(4), 2):
                            samples = []
                            for _ in range(25):
                                next_t[k] += 1_000
                                samples.append([next_t[k], crng.randrange(1_000)])
                            series.append({"labels": {"__name__": "load_test_total", "client": f"c{index}",
                                                      "series": f"s{k}"}, "samples": samples})
                        body, dups = {"series": series}, 0
                        last_batch = body
                    status, raw = _call(conn, "POST", "/write", rid, body)
                    out = json.loads(raw)
                    with lock:
                        seen["sent"] += 0 if dups else 50
                        seen["dups_sent"] += dups
                        seen["accepted"] += out.get("accepted", 0)
                        seen["duplicates"] += out.get("duplicates", 0)
                elif op == "query":
                    q = f'sum(count_over_time(load_test_total{{client="c{index}"}}[1h]))'
                    status, raw = _call(conn, "GET", f"/query?q={quote(q)}&time={base_t + 59 * 60_000}", rid)
                elif op == "doc":
                    doc_id = f"c{index}-d{n}"
                    status, raw = _call(conn, "POST", "/docs", rid, {"id": doc_id, "title": "load test",
                                                                     "body": "loadmarker " + " ".join(
                                                                         crng.choice(("shard", "segment", "merge",
                                                                                      "refresh")) for _ in range(5))})
                    allowed = {201}
                    if status == 201:
                        my_docs.append(doc_id)
                elif op == "search":
                    status, raw = _call(conn, "GET", "/search?q=loadmarker%20segment&k=5", rid)
                    body = json.loads(raw)
                    if status == 200 and body["_shards"]["failed"]:
                        with lock:
                            seen["bad"].append(("shard failed", body["_shards"]))
                else:
                    route = "get"
                    target = my_docs[crng.randrange(len(my_docs))] if my_docs else f"c{index}-missing"
                    status, raw = _call(conn, "GET", f"/docs/{target}", rid)
                    allowed = {200} if my_docs else {404}
                    with lock:
                        seen["gets"] += 1
                        seen["found_gets"] += status == 200
                latency.observe(time.perf_counter() - started)
                with lock:
                    seen["status"].setdefault(route, {})
                    seen["status"][route][status] = seen["status"][route].get(status, 0) + 1
                    if status not in allowed:
                        seen["bad"].append((op, status, raw[:120]))
        finally:
            with lock:
                seen["docs"] += my_docs
            conn.close()

    threads = [threading.Thread(target=client, args=(i,)) for i in range(clients)]
    started = time.perf_counter()
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    wall = time.perf_counter() - started

    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=20)
    st = seen["status"]
    checker = []
    checker.append(("refresh", _call(conn, "POST", "/refresh", "load-refresh")))
    checker.append(("search", _call(conn, "GET", "/search?q=loadmarker&k=1", "load-final-search")))
    q = quote("sum(count_over_time(load_test_total[1h]))")
    checker.append(("query", _call(conn, "GET", f"/query?q={q}&time={base_t + 59 * 60_000}", "load-final-query")))
    for route, (status, _) in checker:  # the checker's own requests are on /metrics too
        st.setdefault(route, {})
        st[route][status] = st[route].get(status, 0) + 1
    raw_search, raw_q = checker[1][1][1], checker[2][1][1]
    _, raw = _call(conn, "GET", "/metrics", "load-metrics")
    metrics = parse_prometheus_text(raw.decode())
    conn.close()
    server.shutdown()
    server.server_close()

    found = json.loads(raw_search)["total"]
    qres = json.loads(raw_q)["data"]["result"]
    counted = float(qres[0]["value"][1]) if qres else 0.0

    def m(route: str, method: str, status: int) -> float:
        return metrics.get(f'http_requests_total{{method="{method}",route="{route}",status="{status}"}}', 0.0)

    routes = {"write": ("/write", "POST"), "query": ("/query", "GET"), "doc": ("/docs", "POST"),
              "search": ("/search", "GET"), "get": ("/docs/{id}", "GET"), "refresh": ("/refresh", "POST")}
    report = {
        "requests": requests, "clients": clients, "wall_s": wall, "req_per_s": requests / wall if wall else 0.0,
        "latency_ms": {k: v * 1000 for k, v in latency.percentiles().items()},
        "statuses": {k: dict(sorted(v.items())) for k, v in sorted(st.items())},
        "samples_sent": seen["sent"], "duplicates_sent": seen["dups_sent"], "docs_created": len(seen["docs"]),
        "search_found": found, "samples_counted_by_query": counted,
    }
    report["checks"] = {
        "only documented statuses (a real-time get of an own document is always 200), no failed shards":
            not seen["bad"],
        "every sample accepted once, every retried sample counted as a duplicate":
            seen["accepted"] == seen["sent"] and seen["duplicates"] == seen["dups_sent"],
        "count_over_time over every series = samples accepted": counted == seen["sent"],
        "after a refresh, search finds exactly the documents created": found == len(seen["docs"]),
        "metrics: tsdb_samples_appended_total and duplicates match the clients":
            metrics.get("tsdb_samples_appended_total") == seen["sent"]
            and metrics.get("tsdb_samples_duplicate_total") == seen["dups_sent"],
        "metrics: search_docs_total{result=created} = documents created":
            metrics.get('search_docs_total{result="created"}') == len(seen["docs"]),
        "metrics: every request counted under its route and status": all(
            m(*routes[r], s) == n for r, by in st.items() for s, n in by.items()),
        "client histogram saw every request": latency.count == requests,
    }
    return report


def print_http_run(report: dict) -> None:
    """Print the real-run numbers and the correctness checks."""
    lat = report["latency_ms"]
    print(f"\nReal HTTP run (machine-dependent): {report['requests']:,} requests from {report['clients']} keep-alive "
          f"clients, in-process server on a free port")
    print(f"  {report['req_per_s']:,.0f} req/s, p50 {lat['p50']:.2f} ms, p95 {lat['p95']:.2f} ms, p99 {lat['p99']:.2f} ms")
    print(f"  statuses {report['statuses']}")
    print(f"  {report['samples_sent']:,} samples sent once and {report['duplicates_sent']:,} again as retries; "
          f"{report['docs_created']:,} documents created, {report['search_found']:,} found after the refresh")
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
