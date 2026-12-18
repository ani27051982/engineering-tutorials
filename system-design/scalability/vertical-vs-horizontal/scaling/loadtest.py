"""``make load-test``: the deterministic tables, then a short real HTTP run.

Part 1 prints the vertical scaling curve (example 1) and the ramp of
:mod:`scaling.simulation` for all six setups, with the knee of each, plus the
two failure runs (virtual clock, same numbers on every machine; the
regression suite checks them against ``tests/regression/golden/``).

Part 2 starts the real HTTP API in this process on a free port (port 0),
once with one global lock and once with 64 striped locks, and sends a few
thousand requests from several client threads over keep-alive connections:
90% ``GET /products/<id>`` and 10% ``POST /orders`` for one or two products,
some of which have only a little stock so that orders race for the last
units. Timings depend on the machine (and on Python's interpreter lock), so
the run only *checks correctness*: no unexpected status, no product sold
beyond its stock, every product's final stock equals its initial stock minus
the units the clients were told they got, and ``/metrics`` counts exactly
what the clients saw.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import random
import threading
import time

from scaling.examples import vertical_scaling
from scaling.http_api import build_service, make_server, serve_in_background
from scaling.metrics import Histogram, parse_prometheus_text
from scaling.simulation import run_all


def _lat(lat: dict) -> str:
    return f"{lat['p50']:>7.1f}{lat['p95']:>7.1f}{lat['p99']:>7.1f}"


def print_vertical(v: dict) -> None:
    """Throughput by cores for the global lock, striped locks and a flash sale, with the fits."""
    curves = v["curves"]
    print("1. One box, more cores (closed loop at saturation, requests/s)")
    print(f"{'cores':>6}" + "".join(f"{name:>24}" for name in ("global lock", "64 striped locks",
                                                               "striped, flash sale")))
    for i, row in enumerate(curves["global_lock"]["rows"]):
        cells = [curves[k]["rows"][i]["throughput_per_s"] for k in ("global_lock", "striped_64",
                                                                     "striped_64_flash_sale")]
        print(f"{row['cores']:>6}" + "".join(f"{c:>24,.0f}" for c in cells))
    for key, name in (("global_lock", "global lock"), ("striped_64", "striped"),
                      ("striped_64_flash_sale", "flash sale")):
        u, a = curves[key]["usl"], curves[key]["amdahl"]
        peak = f"peak at {u['peak_n']:.1f} cores" if u["peak_n"] else "no peak"
        print(f"   {name:<12} USL sigma {u['sigma']:.4f} kappa {u['kappa']:.5f} (R^2 {u['r2']:.3f}, {peak}); "
              f"Amdahl sigma {a['sigma']:.4f} (R^2 {a['r2']:.3f})")


def print_ramps(results: dict) -> None:
    """The knee of every setup and the step after it."""
    t = results["traffic"]
    print(f"\n2. Ramp to the knee (virtual clock, {results['step_ms']:.0f} ms per step, {t['write_share']:.0%} orders, "
          f"Zipf {t['zipf_s']} over {t['products']:,} products; SLO p99 <= {t['slo_p99_ms']:.0f} ms and < 1% errors)")
    head = (f"{'setup':<44}{'cores':>6}{'knee/s':>8}{'p50':>7}{'p95':>7}{'p99':>7}{'hit':>6}"
            f"{'next step':>11}{'p99':>8}{'errors':>8}  {'bottleneck':<11}{'$/month':>9}{'$/1k rps':>9}")
    print(head)
    for r in results["ramps"]:
        k, a = r["at_knee"], r["past_knee"]
        print(f"{r['name']:<44}{r['cores']:>6}{r['knee_per_s']:>8,}{_lat(k['latency_ms'])}{k['cache_hit_rate']:>6.2f}"
              f"{a['offered_per_s']:>11,}{a['latency_ms']['p99']:>8.1f}{a['error_rate']:>8.1%}  "
              f"{r['bottleneck_past_knee']:<11}{r['usd_per_month']:>9,.0f}{r['usd_per_month_per_1k_rps']:>9,.0f}")
    print("\n   Ramp of H1 (8 x 4 cores, round robin, one primary): the shared database saturates first")
    print(f"   {'offered':>8}{'served':>8}{'errors':>8}{'p50':>7}{'p95':>7}{'p99':>7}{'hit':>6}{'app':>6}{'db':>6}")
    for row in results["ramps"][3]["rows"]:
        u = row["utilisation"]
        print(f"   {row['offered_per_s']:>8,}{row['throughput_per_s']:>8,.0f}{row['error_rate']:>8.1%}"
              f"{_lat(row['latency_ms'])}{row['cache_hit_rate']:>6.2f}{u.get('app', 0):>6.2f}"
              f"{u.get('db primary', 0):>6.2f}")


def print_failures(results: dict) -> None:
    """Per-second rows of the two failure runs."""
    f = results["failures"]
    print("\n3. A crash 1 s into a 4 s run")
    for side, label in (("vertical", f"big box ({f['vertical']['rate_per_s']:,}/s, standby after 2 s, cold cache)"),
                        ("horizontal", f"1 of 8 boxes ({f['horizontal']['rate_per_s']:,}/s, pulled after 1 s, "
                                       "clients retry once)")):
        print(f"   {label}")
        for i, s in enumerate(f[side]["seconds"]):
            print(f"     second {i + 1}: served {s['throughput_per_s']:>7,.0f}/s, errors {s['error_rate']:>7.2%}, "
                  f"retried {s['retried']:>6,}, p99 {s['latency_ms']['p99']:>6.1f} ms, cache hit "
                  f"{s['cache_hit_rate']:.2f}")


def _call(conn: http.client.HTTPConnection, method: str, path: str, body: dict | None = None,
          headers: dict | None = None) -> tuple[int, bytes, dict]:
    conn.request(method, path, body=json.dumps(body).encode() if body is not None else None,
                 headers={"Content-Type": "application/json", **(headers or {})})
    resp = conn.getresponse()
    return resp.status, resp.read(), {k.lower(): v for k, v in resp.getheaders()}


def run_http_load(requests: int = 3_000, clients: int = 8, stripes: int = 64, products: int = 200,
                  scarce: int = 10, seed: int = 7) -> dict:
    """Drive the real HTTP API with ``clients`` threads; return timings and checked counters."""
    service = build_service(stripes=stripes, cache_ttl_ms=200.0, work_s=0.0002)
    server = make_server(service)
    serve_in_background(server)
    port = server.server_address[1]
    rng = random.Random(seed)
    pids = [f"p{i:04d}" for i in range(products)]
    scarce_ids = pids[-scarce:]  # the least popular products have only a few units left
    initial = {pid: (10 if pid in scarce_ids else 100_000) for pid in pids}
    setup = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    for pid, stock in initial.items():
        status, _, _ = _call(setup, "PUT", f"/products/{pid}", {"name": pid, "price_cents": 999, "stock": stock})
        assert status == 200
    # Wait until both replicas have applied the setup writes; a GET before that may answer 404 from a
    # replica that has not seen the product yet (the stale read in its plainest form).
    for _ in range(200):
        _, raw, _ = _call(setup, "GET", "/metrics")
        lag = parse_prometheus_text(raw.decode())
        if all(v == 0 for k, v in lag.items() if k.startswith("catalog_replica_lag_writes")):
            break
        time.sleep(0.02)
    setup.close()

    plans: list[list[tuple]] = [[] for _ in range(clients)]
    for i in range(requests):
        if rng.random() < 0.10:
            count = 1 + (rng.random() < 0.3)
            chosen = rng.sample(scarce_ids, 1) if rng.random() < 0.5 else []
            while len(chosen) < count:
                p = pids[min(products - 1, int(rng.paretovariate(1.2)) - 1)]
                if p not in chosen:
                    chosen.append(p)
            plans[i % clients].append(("order", [(p, 1 + rng.randrange(2)) for p in chosen]))
        else:
            plans[i % clients].append(("get", pids[min(products - 1, int(rng.paretovariate(1.2)) - 1)]))

    demand = dict.fromkeys(pids, 0)
    for plan in plans:
        for kind, arg in plan:
            if kind == "order":
                for p, q in arg:
                    demand[p] += q
    contested = [p for p in scarce_ids if demand[p] > initial[p]]
    latency = Histogram("client_latency_seconds", "client-side latency", window=None)
    lock = threading.Lock()
    seen = {"get": 0, "order": 0, "200": 0, "201": 0, "409": 0, "other": [], "bad_request_id": 0,
            "sold": dict.fromkeys(pids, 0)}

    def client(index: int) -> None:
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        try:
            for n, (kind, arg) in enumerate(plans[index]):
                rid = f"load-{index}-{n}"
                started = time.perf_counter()
                if kind == "get":
                    status, raw, headers = _call(conn, "GET", f"/products/{arg}", headers={"X-Request-ID": rid})
                else:
                    status, raw, headers = _call(conn, "POST", "/orders",
                                                 {"items": [{"product_id": p, "qty": q} for p, q in arg]},
                                                 {"X-Request-ID": rid})
                latency.observe(time.perf_counter() - started)
                with lock:
                    seen[kind] += 1
                    seen["bad_request_id"] += headers.get("x-request-id") != rid
                    if kind == "get" and status == 200:
                        seen["200"] += 1
                    elif kind == "order" and status == 201:
                        seen["201"] += 1
                        for p, q in arg:
                            seen["sold"][p] += q
                    elif kind == "order" and status == 409:
                        seen["409"] += 1
                    else:
                        seen["other"].append((kind, status, raw[:80]))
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
    _, raw, _ = _call(conn, "GET", "/metrics")
    metrics = parse_prometheus_text(raw.decode())
    stock_ok = True
    oversold = 0
    for pid in pids:
        status, raw, _ = _call(conn, "GET", f"/products/{pid}?consistency=primary")
        final = json.loads(raw)["stock"] if status == 200 else None
        stock_ok &= final == initial[pid] - seen["sold"][pid]
        oversold += max(0, seen["sold"][pid] - initial[pid])
    conn.close()
    server.shutdown()
    server.server_close()

    def m(name: str) -> float:
        return metrics.get(name, 0.0)

    gets_counted = sum(v for k, v in metrics.items()
                       if k.startswith('http_requests_total{method="GET",route="/products/{id}"'))
    orders_counted = sum(v for k, v in metrics.items() if k.startswith('http_requests_total{method="POST"'))
    reads_counted = sum(v for k, v in metrics.items() if k.startswith("catalog_reads_total"))
    report = {
        "requests": requests,
        "clients": clients,
        "stripes": stripes,
        "gets": seen["get"],
        "orders": seen["order"],
        "placed": seen["201"],
        "out_of_stock": seen["409"],
        "contested_products": len(contested),
        "wall_s": wall,
        "req_per_s": requests / wall if wall else 0.0,
        "latency_ms": {k: v * 1000 for k, v in latency.percentiles().items()},
        "lock_wait_ms": m("catalog_lock_wait_seconds_total") * 1000,
        "lock_contended": m("catalog_lock_contended_total"),
        "stale_reads": sum(v for k, v in metrics.items() if k.startswith("catalog_stale_reads_total")),
    }
    report["checks"] = {
        "no unexpected status (only 200, 201, 409) and every X-Request-ID echoed":
            not seen["other"] and not seen["bad_request_id"],
        "no product sold beyond its stock": oversold == 0,
        "final stock = initial - units sold, for every product": stock_ok,
        "scarce products asked for beyond their stock sold out (orders raced for the last units)":
            bool(contested) and all(seen["sold"][p] >= initial[p] - 1 for p in contested),
        "metrics: orders placed and 409s = what clients saw":
            m('catalog_orders_total{result="placed"}') == seen["201"]
            and m('catalog_orders_total{result="out_of_stock"}') == seen["409"],
        "metrics: every request counted (GETs, POSTs, reads by source)":
            gets_counted == seen["get"] and orders_counted == seen["order"] and reads_counted == seen["get"],
        "metrics: units sold = sum of units in placed orders":
            m("catalog_units_sold_total") == sum(seen["sold"].values()),
        "client histogram saw every request": latency.count == requests,
    }
    return report


def print_http_run(report: dict) -> None:
    """Print the real-run numbers and the correctness checks."""
    lat = report["latency_ms"]
    lock = "1 global lock" if report["stripes"] == 1 else f"{report['stripes']} striped locks"
    print(f"\nReal HTTP run, {lock} (machine-dependent): {report['requests']:,} requests from {report['clients']} "
          f"keep-alive clients ({report['gets']:,} GET, {report['orders']:,} orders: {report['placed']:,} placed, "
          f"{report['out_of_stock']:,} out of stock)")
    print(f"  {report['req_per_s']:,.0f} req/s, p50 {lat['p50']:.2f} ms, p95 {lat['p95']:.2f} ms, "
          f"p99 {lat['p99']:.2f} ms; lock waits {report['lock_contended']:,.0f} ({report['lock_wait_ms']:,.1f} ms "
          f"in total); stale reads served {report['stale_reads']:,.0f}")
    for name, ok in report["checks"].items():
        print(f"  [{'ok' if ok else 'FAIL'}] {name}")


def main() -> int:
    """Run both parts; exit status 1 if a correctness check failed."""
    print_vertical(vertical_scaling())
    results = run_all()
    print_ramps(results)
    print_failures(results)
    ok = True
    for stripes in (1, 64):
        report = run_http_load(stripes=stripes)
        print_http_run(report)
        ok &= all(report["checks"].values())
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
