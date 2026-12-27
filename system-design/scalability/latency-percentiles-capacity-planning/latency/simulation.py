"""The deterministic load test (``make load-test`` part 1): a stall, four ways of measuring it.

A backend with 4 workers (service ``1 ms + Exp(1 ms)``, about 2,000
requests/s at 100%) is driven at 1,000 requests/s for 30 s of virtual time
and freezes for 2 s at t = 10 s. Four load generators measure it and send
their latencies, in 1 s batches per connection, to the real
:class:`~latency.service.LatencyService` on a :class:`FakeClock`, which
answers the percentiles:

1. closed loop, 10 connections, each waits for its answer and then
   carries on at its rate: the stall swallows requests (coordinated omission);
2. the same samples, sent with ``expected_interval_ms`` so the service adds
   the missing ones (HdrHistogram's correction);
3. closed loop keeping its schedule, each latency from its intended start;
4. open loop: Poisson arrivals at 1,000/s, whatever the backend does.

Errors are answers slower than the 1 s client deadline; the throughput
(``ok/s``) counts only the answers within it. A second table
shows what the service answers for run 3 when asked the right and the
wrong way (merged vs averaged across connections, a 10 s window with the
stall vs one without, since start).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import defaultdict

from latency.clock import FakeClock
from latency.loadgen import Request, ServerModel, run_closed_schedule, run_open
from latency.service import Config, LatencyService
from latency.sketches import exact_quantile
from latency.tail import round_floats

DURATION_MS = 30_000.0
RATE_PER_S = 1_000.0
CONNECTIONS = 10
DEADLINE_MS = 1_000.0
STALL = (10_000.0, 2_000.0)
QS = (0.5, 0.95, 0.99, 0.999)


def backend() -> ServerModel:
    """4 workers, service 1 ms + Exp(1 ms), a 2 s stall at t = 10 s."""
    return ServerModel(workers=4, base_ms=1.0, extra_ms=1.0, stalls=[STALL])


def _drive(svc: LatencyService, clock: FakeClock, series: str, requests: list[Request], use_intended: bool,
           expected_interval_ms: float | None, window_checks: dict | None = None) -> dict:
    """Send the latencies to the service in 1 s batches per connection, in time order."""
    batches: dict[int, dict[int, list[float]]] = defaultdict(lambda: defaultdict(list))
    for r in requests:
        lat = r.corrected_ms if use_intended else r.measured_ms
        batches[int(r.done_ms // 1000)][r.conn].append(round(lat, 3))
    ingested = corrected = 0
    windows = {}
    for second in sorted(batches):
        clock.set(max(clock.now_ms(), second * 1000 + 999))
        for conn, lats in sorted(batches[second].items()):
            res = svc.ingest(series, f"conn-{conn:02d}", lats, batch_id=f"{series}-{conn}-{second}",
                             timestamp_ms=second * 1000 + 500, expected_interval_ms=expected_interval_ms)
            assert res.status == "ok", res
            ingested += res.accepted
            corrected += res.corrected_added
        if window_checks is not None and second + 1 in window_checks:
            q = svc.query(series, QS, window_ms=10_000)
            windows[window_checks[second + 1]] = q["percentiles_ms"]["p99"]
    return {"ingested": ingested, "corrected_added": corrected, "windows": windows}


def run_config(name: str, seed: int) -> tuple[dict, list[Request]]:
    """One configuration: generate, record through the service, read back."""
    server = backend()
    per_conn = RATE_PER_S / CONNECTIONS
    if name == "closed loop, waits (coordinated omission)":
        reqs = run_closed_schedule(server, CONNECTIONS, per_conn, DURATION_MS, seed, catch_up=False)
        use_intended, interval = False, None
    elif name == "closed loop + expected-interval correction":
        reqs = run_closed_schedule(server, CONNECTIONS, per_conn, DURATION_MS, seed, catch_up=False)
        use_intended, interval = False, 1000 / per_conn
    elif name == "closed loop, from intended start":
        reqs = run_closed_schedule(server, CONNECTIONS, per_conn, DURATION_MS, seed, catch_up=True)
        use_intended, interval = True, None
    elif name == "open loop, Poisson arrivals":
        reqs = run_open(server, RATE_PER_S, DURATION_MS, seed)
        use_intended, interval = True, None
    else:
        raise ValueError(name)
    clock = FakeClock(0)
    svc = LatencyService(clock, Config(interval_ms=10_000, slots=60))
    series = "load"
    checks = {20: "stall window 10-20 s", 30: "calm window 20-30 s"}
    fed = _drive(svc, clock, series, reqs, use_intended, interval, checks)
    q = svc.query(series, QS, per_host=True)
    lat = sorted((r.corrected_ms if use_intended else r.measured_ms) for r in reqs)
    errors = sum(1 for v in lat if v > DEADLINE_MS)
    row = {
        "name": name,
        "requests_sent": len(reqs),
        "samples_recorded": q["count"],
        "corrected_added": fed["corrected_added"],
        "throughput_per_s": (len(reqs) - errors) / (DURATION_MS / 1000),  # answers within the deadline
        "errors": errors,
        "error_rate": errors / len(reqs),
        "latency_ms": {k: v for k, v in q["percentiles_ms"].items()},
        "max_ms": q["max_ms"],
        "exact_p99_ms": exact_quantile(lat, 0.99) if interval is None else None,
        "windows_p99_ms": fed["windows"],
        "average_of_connection_p99_ms": q["average_of_host_percentiles_ms"]["p99"],
        "connections": len(q["hosts"]),
    }
    return row, reqs


CONFIGS = ("closed loop, waits (coordinated omission)", "closed loop + expected-interval correction",
           "closed loop, from intended start", "open loop, Poisson arrivals")


def run_all(seed: int = 71) -> dict:
    """Every configuration (the numbers in ``golden/load_simulation.json``)."""
    rows = [run_config(name, seed)[0] for name in CONFIGS]
    honest = rows[2]
    views = [
        {"question": "p99 of the whole run, histograms merged across connections", "p99_ms": honest["latency_ms"]["p99"]},
        {"question": "p99 of the whole run, exact (every sample sorted)", "p99_ms": honest["exact_p99_ms"]},
        {"question": "average of the 10 connections' p99s (wrong)", "p99_ms": honest["average_of_connection_p99_ms"]},
        {"question": "p99 of the 10 s window with the stall", "p99_ms": honest["windows_p99_ms"]["stall window 10-20 s"]},
        {"question": "p99 of a 10 s window without it", "p99_ms": honest["windows_p99_ms"]["calm window 20-30 s"]},
    ]
    return round_floats({
        "workload": {"rate_per_s": RATE_PER_S, "connections": CONNECTIONS, "duration_s": DURATION_MS / 1000,
                     "backend": "4 workers, service 1 ms + Exp(1 ms) (about 2,000/s at 100%)",
                     "stall": f"{STALL[1]:,.0f} ms at t = {STALL[0] / 1000:g} s", "deadline_ms": DEADLINE_MS,
                     "batch": "1 s per connection, with a batch id", "seed": seed},
        "runs": rows,
        "service_views": views,
    }, 4)
