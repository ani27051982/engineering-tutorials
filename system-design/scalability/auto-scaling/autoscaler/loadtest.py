"""``make load-test``: the deterministic simulation tables, then a real HTTP burst.

Part 1 prints the tables of :mod:`autoscaler.simulation` (virtual clock, the
same numbers on every machine; the regression suite checks them against
``tests/regression/golden/load_simulation.json``): six policies on four
traffic shapes (instance-hours, p50/p95/p99, drops, scale events, whether the
SLO of p99 at most 1 s and at most 0.1% dropped was met), then three failures
with and without their mitigation.

Part 2 starts the real service and HTTP API in this process on a free port
(port 0), with one instance of four slots. Client threads send a burst of
``POST /work`` requests (each hashes a buffer and waits ``io_ms``, like a
call to a database) over keep-alive connections, while a monitor thread
polls ``GET /state``. Timings depend on the machine, so the run only *checks
behaviour*: every request answered 200, the controller scaled up while the
burst ran and back down to the minimum after it, scale-in killed nothing, and
``/metrics`` agrees with what the clients saw. Exit status 1 if a check fails.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import http.client
import json
import sys
import threading
import time
from collections import defaultdict

from autoscaler.http_api import make_server, serve_in_background
from autoscaler.live import LiveConfig, LiveService
from autoscaler.metrics import Histogram, parse_prometheus_text
from autoscaler.simulation import run_all


def _lat(lat: dict) -> str:
    return f"{lat['p50']:>8,.0f}{lat['p95']:>8,.0f}{lat['p99']:>8,.0f}"


def _runs(rows: list[dict], label: str = "policy", width: int = 36) -> None:
    print(f"{label:<{width}}{'inst-h':>8}{'p50':>8}{'p95':>8}{'p99':>8}{'dropped':>9}{'drop %':>8}"
          f"{'peak':>6}{'up/down':>9}{'SLO':>5}")
    for r in rows:
        ev = r["scale_events"]
        print(f"{r['name']:<{width}}{r['instance_hours']:>8.2f}{_lat(r['latency_ms'])}{r['dropped']:>9,}"
              f"{r['drop_rate']:>8.2%}{r['peak_ready']:>6}{ev['up']:>5}/{ev['down']:<3}"
              f"{'yes' if r['meets_slo'] else 'no':>5}")


def print_simulation(r: dict) -> None:
    """Print every table of the load simulation."""
    s = r["setup"]
    print(f"Simulation (virtual clock, deterministic): {s['horizon_s'] // 60:.0f} minutes per run, one instance "
          f"serves {s['rps_per_instance_at_100pct']} req/s at 100% CPU, min {s['min']}, max {s['max']}, ready "
          f"{s['time_to_ready_s']:g} s after launch, warm-up {s['warmup_s']:g} s, a decision every "
          f"{s['interval_s']:g} s on a {s['window_s']:g} s window. Latency in ms. SLO: p99 <= "
          f"{s['slo']['p99_ms']:g} ms and <= {s['slo']['max_drop_rate']:.1%} dropped.")
    for n, (key, shape) in enumerate(r["shapes"].items(), 1):
        print(f"\n{n}. {key}: {shape['describe']} (peak {shape['peak_rps']:g} req/s)")
        _runs(shape["runs"])
    titles = {"metrics_outage": "metrics pipeline down from 600 to 1100 s (daily shape, target CPU 60%)",
              "bad_deploy": "bad deploy at 200 s, rollback at 1100 s (ramp shape, target CPU 60%)",
              "cold_cache_herd": "3x step at 600 s onto a database that takes 25 cache misses/s"}
    for n, (key, rows) in enumerate(r["failures"].items(), len(r["shapes"]) + 1):
        print(f"\n{n}. Failure: {titles.get(key, key)}")
        print(f"{'configuration':<36}{'inst-h':>8}{'p99':>8}{'dropped':>9}{'failed launches':>17}"
              f"{'frozen':>8}{'DB wait max':>13}")
        for x in rows:
            print(f"{x['name']:<36}{x['instance_hours']:>8.2f}{x['latency_ms']['p99']:>8,.0f}{x['dropped']:>9,}"
                  f"{x['failed_launches']:>17}{x['decisions'].get('frozen', 0):>8}{x['db_peak_wait_s']:>12.2f}s")


def run_http_load(clients: int = 24, requests: int = 2000, io_ms: int = 40, hash_rounds: int = 200,
                  config: LiveConfig | None = None, settle_timeout_s: float = 30.0) -> dict:
    """Drive the real HTTP API with a burst; return timings, the timeline and the checks."""
    service = LiveService(config or LiveConfig()).start()
    server = make_server(service)
    serve_in_background(server)
    port = server.server_address[1]
    n_min = service.fleet.config.min_size
    latency = Histogram("client_latency_seconds", "client-side latency", window=None)
    lock = threading.Lock()
    statuses: dict[int, int] = defaultdict(int)
    echoed = {"ok": 0, "bad": 0}
    served_by: dict[str, int] = defaultdict(int)
    counter = iter(range(requests))

    def client(index: int) -> None:
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=30)
        try:
            while True:
                with lock:
                    n = next(counter, None)
                if n is None:
                    return
                rid = f"burst-{n:06d}"
                started = time.perf_counter()
                conn.request("POST", "/work", body=json.dumps({"io_ms": io_ms, "hash_rounds": hash_rounds}),
                             headers={"Content-Type": "application/json", "X-Request-ID": rid})
                resp = conn.getresponse()
                raw = resp.read()
                latency.observe(time.perf_counter() - started)
                with lock:
                    statuses[resp.status] += 1
                    echoed["ok" if resp.getheader("X-Request-ID") == rid else "bad"] += 1
                    if resp.status == 200:
                        served_by[json.loads(raw)["instance"]] += 1
        finally:
            conn.close()

    timeline: list[tuple[float, int, int, int]] = []   # (seconds since start, desired, ready, queue)
    stop_monitor = threading.Event()
    t0 = time.perf_counter()

    def state() -> dict:
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        try:
            conn.request("GET", "/state")
            return json.loads(conn.getresponse().read())
        finally:
            conn.close()

    def monitor() -> None:
        while not stop_monitor.is_set():
            s = state()
            timeline.append((time.perf_counter() - t0, s["desired"], s["ready"], s["queue_depth"]))
            stop_monitor.wait(0.1)

    mon = threading.Thread(target=monitor, daemon=True)
    mon.start()
    threads = [threading.Thread(target=client, args=(i,)) for i in range(clients)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    burst_s = time.perf_counter() - t0
    settled_after = None
    deadline = time.perf_counter() + settle_timeout_s
    while time.perf_counter() < deadline:
        s = state()
        if s["settled"] and s["desired"] == n_min:
            settled_after = time.perf_counter() - t0 - burst_s
            break
        time.sleep(0.1)
    stop_monitor.set()
    mon.join()
    final = state()
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    conn.request("GET", "/metrics")
    metrics = parse_prometheus_text(conn.getresponse().read().decode())
    conn.close()
    server.shutdown()
    server.server_close()
    service.stop()

    def m(name: str) -> float:
        return metrics.get(name, 0.0)

    first_up = next((t for t, d, _, _ in timeline if d > n_min), None)
    peak_t = max(timeline, key=lambda x: (x[2], -x[0])) if timeline else (0.0, 0, 0, 0)
    ok = statuses.get(200, 0)
    report = {
        "clients": clients, "requests": requests, "io_ms": io_ms, "hash_rounds": hash_rounds,
        "burst_s": burst_s, "req_per_s": requests / burst_s if burst_s else 0.0,
        "latency_ms": {k: v * 1000 for k, v in latency.percentiles().items()},
        "statuses": dict(sorted(statuses.items())), "min": n_min, "max": service.fleet.config.max_size,
        "first_scale_up_s": first_up, "peak_ready": final["peak_ready"], "peak_ready_at_s": peak_t[0],
        "back_at_min_after_burst_s": settled_after, "scale_events": final["scale_events"],
        "instances_used": len(served_by), "instance_seconds": final["instance_seconds"],
        "decisions": {k.split('"')[1]: int(v) for k, v in metrics.items()
                      if k.startswith("autoscaler_decisions_total{")},
    }
    report["checks"] = {
        "every request answered 200": ok == requests and set(statuses) == {200},
        "every response echoed its X-Request-ID": echoed["ok"] == requests and echoed["bad"] == 0,
        "the controller scaled up during the burst": final["peak_ready"] > n_min and final["scale_events"]["up"] >= 1,
        "more than one instance served the burst": len(served_by) > 1,
        "back at the minimum after the burst": settled_after is not None and final["desired"] == n_min,
        "scaled down at least once": final["scale_events"]["down"] >= 1,
        "scale-in killed no request (drained)": final["killed_requests"] == 0
            and m('work_requests_total{result="lost"}') == 0,
        "/metrics counts every served request": m('work_requests_total{result="ok"}') == ok,
        "/metrics counts every POST /work": m('http_requests_total{method="POST",route="/work",status="200"}') == ok,
        "/metrics scale events match /state": m('autoscaler_scale_events_total{direction="up"}')
            == final["scale_events"]["up"] and m('autoscaler_scale_events_total{direction="down"}')
            == final["scale_events"]["down"],
    }
    return report


def print_http(r: dict) -> None:
    lat = r["latency_ms"]
    print(f"\nReal HTTP run (this machine, port 0; timings are machine-dependent): {r['clients']} clients sent "
          f"{r['requests']:,} POST /work ({r['io_ms']} ms of IO and {r['hash_rounds']} SHA-256 rounds each) to a "
          f"fleet that starts at {r['min']} instance of 4 slots (max {r['max']}).")
    up = "never" if r["first_scale_up_s"] is None else f"{r['first_scale_up_s']:.1f} s"
    back = "not within the timeout" if r["back_at_min_after_burst_s"] is None \
        else f"{r['back_at_min_after_burst_s']:.1f} s after the burst"
    print(f"  burst {r['burst_s']:.1f} s, {r['req_per_s']:,.0f} req/s, client latency ms p50 {lat['p50']:.1f}, "
          f"p95 {lat['p95']:.1f}, p99 {lat['p99']:.1f}; answers {r['statuses']}")
    print(f"  first scale-up seen at {up}; peak {r['peak_ready']} ready at {r['peak_ready_at_s']:.1f} s; "
          f"{r['instances_used']} instances served requests; back at {r['min']} {back}")
    print(f"  scale events up {r['scale_events']['up']}, down {r['scale_events']['down']}; decisions "
          f"{r['decisions']}; {r['instance_seconds']:.1f} instance-seconds billed")
    for name, ok in r["checks"].items():
        print(f"  [{'ok' if ok else 'FAIL'}] {name}")


def main() -> int:
    print_simulation(run_all())
    report = run_http_load()
    print_http(report)
    return 0 if all(report["checks"].values()) else 1


if __name__ == "__main__":
    sys.exit(main())
