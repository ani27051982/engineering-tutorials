"""``make load-test``: the deterministic simulation, then a short real HTTP run.

Part 1 prints the tables of :mod:`latency.simulation` (virtual clock, the
same numbers on every machine; the regression suite checks them against
``tests/regression/golden/load_simulation.json``).

Part 2 starts the real HTTP API in this process on a free port (port 0)
and drives it from several client threads over keep-alive connections:
each client posts batches of known latencies (generated from a seed) for
two series under its own host name, resends some batches with the same
``batch_id`` (a retry after a lost answer), and queries percentiles in
between. Timings depend on the machine, so the run only *checks
correctness*: every status is one the API documents, a resent batch is
answered ``duplicate`` and counted once, the final counts equal the unique
samples sent, every merged percentile is within the histogram's relative
error of the exact percentile of what was sent, and ``/metrics`` agrees
with what the clients saw.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import random
import threading
import time

from latency.clock import SystemClock
from latency.histogram import LogLinearHistogram
from latency.http_api import make_server, serve_in_background
from latency.metrics import Histogram, parse_prometheus_text
from latency.service import Config, LatencyService
from latency.simulation import run_all
from latency.sketches import exact_quantile

QS = (0.5, 0.9, 0.99, 0.999)


def _lat(lat: dict) -> str:
    return "".join(f"{lat.get(k, 0.0):>9,.1f}" for k in ("p50", "p95", "p99", "p99.9"))


def print_simulation(results: dict) -> None:
    """Print the simulation tables."""
    w = results["workload"]
    print(f"Simulation (virtual clock, deterministic): {w['rate_per_s']:,.0f} requests/s for {w['duration_s']:g} s over "
          f"{w['connections']} connections to a backend of {w['backend']};")
    print(f"it stalls for {w['stall']}. Latencies go to the real LatencyService in {w['batch']}; errors = answers "
          f"slower than the {w['deadline_ms']:,.0f} ms deadline.")
    head = (f"{'configuration':<44}{'sent':>8}{'recorded':>9}{'ok/s':>8}{'errors':>8}{'err %':>7}"
            f"{'p50':>9}{'p95':>9}{'p99':>9}{'p99.9':>9}{'max':>9}")
    print("\n1. One stall, four ways of measuring it (latency in ms, from the service's merged histogram)\n" + head)
    for r in results["runs"]:
        print(f"{r['name']:<44}{r['requests_sent']:>8,}{r['samples_recorded']:>9,}{r['throughput_per_s']:>8,.0f}"
              f"{r['errors']:>8,}{r['error_rate']:>7.2%}{_lat(r['latency_ms'])}{r['max_ms']:>9,.1f}")
    print("\n2. What the service answers for run 3 (closed loop, from intended start)")
    for v in results["service_views"]:
        print(f"   {v['question']:<62}{v['p99_ms']:>10,.1f} ms")


def _post(conn: http.client.HTTPConnection, path: str, body: dict, rid: str) -> tuple[int, dict]:
    raw = json.dumps(body).encode()
    conn.request("POST", path, body=raw, headers={"Content-Type": "application/json", "X-Request-ID": rid,
                                                  "Content-Length": str(len(raw))})
    resp = conn.getresponse()
    return resp.status, json.loads(resp.read())


def _get(conn: http.client.HTTPConnection, path: str, rid: str) -> tuple[int, bytes]:
    conn.request("GET", path, headers={"X-Request-ID": rid})
    resp = conn.getresponse()
    return resp.status, resp.read()


def _sample_us(rng: random.Random, series: str) -> int:
    """A latency in whole microseconds (sent as ms with 3 decimals, so the server stores it exactly)."""
    if series == "checkout":
        ms = 40 * rng.lognormvariate(0, 0.5) if rng.random() < 0.97 else 900 * rng.lognormvariate(0, 0.3)
    else:
        ms = 8 * rng.lognormvariate(0, 0.3) if rng.random() < 0.95 else 120 * rng.lognormvariate(0, 0.4)
    return max(1, int(round(ms * 1000)))


def run_http_load(requests: int = 2_400, clients: int = 8, batch: int = 50, seed: int = 7) -> dict:
    """Drive the real HTTP API with ``clients`` threads; return timings and checked results."""
    service = LatencyService(SystemClock(), Config())
    server = make_server(service)
    serve_in_background(server)
    port = server.server_address[1]
    plans: list[list[tuple]] = [[] for _ in range(clients)]
    sent: dict[str, list[int]] = {"checkout": [], "search": []}
    rng = random.Random(seed)
    for k in range(clients):
        posted: list[tuple] = []
        for i in range(requests // clients):
            u = rng.random()
            if u < 0.70 or not posted:
                series = "checkout" if rng.random() < 0.5 else "search"
                values = [_sample_us(rng, series) for _ in range(batch)]
                op = ("POST", series, f"c{k}-b{i}", values)
                posted.append(op)
                sent[series].extend(values)
            elif u < 0.80:
                op = rng.choice(posted)  # the same batch again: a retry after a lost answer
            else:
                op = ("GET", "checkout" if rng.random() < 0.5 else "search", None, None)
            plans[k].append(op)

    latency = Histogram("client_latency_seconds", "client-side latency", window=None)
    lock = threading.Lock()
    seen = {"posts": {}, "dups": 0, "gets": {}, "bad": [], "first_posts": 0}

    def client(index: int) -> None:
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        done_batches: set[str] = set()
        try:
            for n, (method, series, batch_id, values) in enumerate(plans[index]):
                rid = f"load-{index}-{n}"
                started = time.perf_counter()
                if method == "POST":
                    status, body = _post(conn, "/samples", {"series": series, "host": f"client-{index}",
                                                            "batch_id": batch_id,
                                                            "latencies_ms": [v / 1000 for v in values]}, rid)
                    latency.observe(time.perf_counter() - started)
                    expect = "duplicate" if batch_id in done_batches else "ok"
                    with lock:
                        seen["posts"][status] = seen["posts"].get(status, 0) + 1
                        if status != 200 or body.get("status") != expect or body.get("accepted") != len(values):
                            seen["bad"].append((rid, status, body))
                        if expect == "duplicate":
                            seen["dups"] += 1
                        else:
                            seen["first_posts"] += 1
                    done_batches.add(batch_id)
                else:
                    status, raw = _get(conn, f"/percentiles?series={series}&q=50,99", rid)
                    latency.observe(time.perf_counter() - started)
                    with lock:
                        seen["gets"][status] = seen["gets"].get(status, 0) + 1
                        if status not in (200, 404):
                            seen["bad"].append((rid, status, raw[:80]))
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
    answers = {}
    for series in sent:
        q = ",".join(f"{x * 100:g}" for x in QS)
        _, raw = _get(conn, f"/percentiles?series={series}&q={q}&per_host=1", f"load-final-{series}")
        answers[series] = json.loads(raw)
    _, raw = _get(conn, "/metrics", "load-metrics")
    metrics = parse_prometheus_text(raw.decode())
    conn.close()
    server.shutdown()
    server.server_close()

    bound = LogLinearHistogram(2).relative_error
    accuracy = {}
    within = True
    for series, values in sent.items():
        values.sort()
        rows = {}
        for q in QS:
            name = f"p{q * 100:g}"
            exact = exact_quantile(values, q) / 1000
            got = answers[series]["percentiles_ms"][name]
            err = abs(got - exact) / exact
            rows[name] = {"service_ms": got, "exact_ms": exact, "relative_error": err}
            within = within and err <= bound + 1e-9
        accuracy[series] = rows
    unique = sum(len(v) for v in sent.values())
    total_posts = sum(seen["posts"].values())
    total_gets = sum(seen["gets"].values())

    def counted(method: str, route: str, status: int) -> float:
        return metrics.get(f'http_requests_total{{method="{method}",route="{route}",status="{status}"}}', 0.0)

    report = {
        "requests": total_posts + total_gets, "clients": clients, "wall_s": wall,
        "req_per_s": (total_posts + total_gets) / wall if wall else 0.0,
        "latency_ms": {k: v * 1000 for k, v in latency.percentiles().items()},
        "posts": dict(sorted(seen["posts"].items())), "gets": dict(sorted(seen["gets"].items())),
        "duplicates_sent": seen["dups"], "unique_samples": unique, "accuracy": accuracy,
        "relative_error_bound": bound,
    }
    report["checks"] = {
        "only documented statuses; each first post ok, each resent batch answered duplicate": not seen["bad"],
        "count per series = unique samples sent (duplicates counted once)": all(
            answers[s]["count"] == len(v) for s, v in sent.items()),
        "every merged percentile within the histogram's relative error of the exact one": within,
        "metrics: every request counted under its route and status": (
            counted("POST", "/samples", 200) == total_posts
            # plus the two final queries per series made above, before the scrape
            and sum(counted("GET", "/percentiles", s) for s in (200, 404)) == total_gets + len(sent)),
        "metrics: samples accepted = unique samples, duplicates = resent samples": (
            metrics.get('latency_samples_total{result="accepted"}', 0.0) == unique
            and metrics.get('latency_samples_total{result="duplicate"}', 0.0) == seen["dups"] * batch),
        "metrics: ingested_latency_seconds_count adds up per series": all(
            metrics.get(f'ingested_latency_seconds_count{{series="{s}"}}', -1) == len(v) for s, v in sent.items()),
        "client histogram saw every request": latency.count == total_posts + total_gets,
    }
    return report


def print_http_run(report: dict) -> None:
    """Print the real-run numbers and the correctness checks."""
    lat = report["latency_ms"]
    print(f"\nReal HTTP run (machine-dependent): {report['requests']:,} requests from {report['clients']} keep-alive "
          f"clients, in-process server on a free port")
    print(f"  {report['req_per_s']:,.0f} req/s, p50 {lat['p50']:.2f} ms, p95 {lat['p95']:.2f} ms, p99 {lat['p99']:.2f} "
          f"ms; POST /samples {report['posts']} ({report['duplicates_sent']} resent batches), GET /percentiles "
          f"{report['gets']}")
    for series, rows in report["accuracy"].items():
        parts = ", ".join(f"{k} {r['service_ms']:,.2f} vs {r['exact_ms']:,.2f} ms" for k, r in rows.items())
        print(f"  {series}: service vs exact: {parts}")
    print(f"  ({report['unique_samples']:,} unique samples; allowed relative error {report['relative_error_bound']:.2%})")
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
