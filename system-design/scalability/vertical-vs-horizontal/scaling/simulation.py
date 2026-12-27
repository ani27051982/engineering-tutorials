"""``make load-test`` part (a): ramp every setup until it breaks, on a virtual clock.

Six deployments of the same catalogue (see :data:`SETUPS`), three scaled up
and three scaled out, are each driven through a ramp of offered load (400 ms
per step, Poisson arrivals, 10% orders, Zipf product popularity) by
:func:`scaling.cluster.run`. For every step the table has throughput, error
rate, p50/p95/p99 and the utilisation of each tier; the **knee** is the
highest step that still meets the SLO (p99 at most 25 ms and under 1% errors).
Past the knee latency climbs to the client deadline (250 ms) and requests
start to fail, which is what "the knee" means on a real dashboard.

Then two failure runs: the big box crashing at 10,000/s, 83% of its knee (the
standby takes over after 2 s with a cold cache), against one of eight small
boxes crashing at 16,000/s, 67% of theirs (the health check pulls it after 1 s;
clients retry once on the next node of the ring).

Everything is deterministic: the same numbers on every machine, checked
against ``tests/regression/golden/load_simulation.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import functools
from dataclasses import asdict

from scaling.cluster import Failure, Setup, Traffic, run
from scaling.cost import LB_USD_PER_MONTH, instance

STEP_MS = 400.0
GRID = (1_000, 2_000, 4_000, 6_000, 8_000, 12_000, 16_000, 20_000, 24_000, 28_000, 32_000, 40_000, 48_000,
        56_000, 64_000)


def _usd(*parts: tuple[int, str]) -> float:
    return round(sum(count * instance(name).usd_per_month for count, name in parts), 2)


#: (setup, ramp up to this offered load) - each ramp goes a little past its knee.
SETUPS: tuple[tuple[Setup, int], ...] = (
    (Setup("V1 one 16-core box, global lock", 1, 16, 1, 40_000,
           usd_per_month=_usd((2, "gp.4xlarge"), (2, "gp.2xlarge"))), 12_000),
    (Setup("V2 one 16-core box, striped locks", 1, 16, 64, 40_000,
           usd_per_month=_usd((2, "gp.4xlarge"), (2, "gp.2xlarge"))), 24_000),
    (Setup("V3 one 64-core box, 32-core database", 1, 64, 64, 100_000, db_cores=32,
           usd_per_month=_usd((2, "gp.16xlarge"), (2, "gp.8xlarge"))), 64_000),
    (Setup("H1 8 x 4 cores, round robin, 1 primary", 8, 4, 64, 10_000,
           usd_per_month=_usd((8, "gp.xlarge"), (2, "gp.2xlarge")) + LB_USD_PER_MONTH), 24_000),
    (Setup("H2 8 x 4 cores, hash routing, 2 replicas", 8, 4, 64, 10_000, "consistent_hash", replicas=2,
           usd_per_month=_usd((8, "gp.xlarge"), (4, "gp.2xlarge")) + LB_USD_PER_MONTH), 40_000),
    (Setup("H3 16 x 4 cores, hash routing, 4 shards", 16, 4, 64, 10_000, "consistent_hash", shards=4, replicas=1,
           usd_per_month=_usd((16, "gp.xlarge"), (12, "gp.2xlarge")) + LB_USD_PER_MONTH), 64_000),
)


def meets_slo(row: dict, traffic: Traffic = Traffic()) -> bool:
    """p99 at most the SLO and fewer than 1% errors."""
    return row["latency_ms"]["p99"] <= traffic.slo_p99_ms and row["error_rate"] < 0.01


def ramp(setup: Setup, ramp_to: int, traffic: Traffic = Traffic()) -> dict:
    """Run the ramp for one setup; find its knee."""
    steps = [(rate, STEP_MS) for rate in GRID if rate <= ramp_to]
    rows = run(setup, steps, traffic)
    good = [r for r in rows if meets_slo(r, traffic)]
    knee = max(good, key=lambda r: r["offered_per_s"]) if good else None
    after = next((r for r in rows if knee and r["offered_per_s"] > knee["offered_per_s"]), None)
    return {
        "name": setup.name,
        "setup": asdict(setup),
        "cores": setup.app_nodes * setup.app_cores,
        "rows": rows,
        "knee_per_s": knee["offered_per_s"] if knee else 0,
        "at_knee": knee,
        "past_knee": after,
        "bottleneck_past_knee": after["bottleneck"] if after else None,
        "usd_per_month": setup.usd_per_month,
        "usd_per_month_per_1k_rps": round(setup.usd_per_month / (knee["offered_per_s"] / 1000), 2) if knee else None,
    }


def failure_runs(traffic: Traffic = Traffic()) -> dict:
    """The big box crashing against one of eight small boxes crashing, 1 s into a 4 s run."""
    steps = [(10_000, 1_000.0)] * 4
    vertical = run(SETUPS[1][0], steps, traffic, failure=Failure(at_ms=1_000.0, failover_ms=2_000.0))
    steps = [(16_000, 1_000.0)] * 4
    horizontal = run(SETUPS[4][0], steps, traffic, failure=Failure(at_ms=1_000.0, node=3, detect_ms=1_000.0))
    return {
        "vertical": {"setup": SETUPS[1][0].name, "rate_per_s": 10_000, "crash_at_s": 1.0, "failover_s": 2.0,
                     "seconds": vertical},
        "horizontal": {"setup": SETUPS[4][0].name, "rate_per_s": 16_000, "crash_at_s": 1.0, "detect_s": 1.0,
                       "seconds": horizontal},
    }


@functools.lru_cache(maxsize=1)
def _run_all() -> dict:
    traffic = Traffic()
    return {
        "traffic": asdict(traffic),
        "step_ms": STEP_MS,
        "ramps": [ramp(setup, ramp_to, traffic) for setup, ramp_to in SETUPS],
        "failures": failure_runs(traffic),
    }


def run_all() -> dict:
    """Every ramp and both failure runs (computed once per process; callers get a copy)."""
    import copy

    return copy.deepcopy(_run_all())
