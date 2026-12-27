"""The virtual-clock load test: every policy on every traffic shape, and three failures.

Part 1 of ``make load-test`` (and ``tests/regression/golden/load_simulation.json``).

**Cost against SLO.** A CPU-bound service (0.2 s of CPU per request, 2 worker
slots on 2 cores, so 10 req/s per instance at 100% CPU) on a fleet of 2 to
40 instances; an instance is ready 70 s after launch (60 s boot, readiness
after 10 s of app start, probed every 10 s) and warms up for 60 s. Metrics
are scraped every 15 s and averaged over 60 s; the controller runs every
15 s. Six policies, four shapes of 30 minutes each:

* fixed, sized for the peak at 60% CPU (no autoscaler; every policy below
  also aims at 60%);
* threshold: CPU above 70% adds 1, below 30% removes 1, 300 s cooldown;
* step: +1 at 70%, +3 at 85%, +50% at 95%, -1 below 30%, 60 s cooldown;
* target tracking on CPU 60% (the HPA formula, tolerance 10%);
* target tracking on 6 requests per second per instance (demand, like an
  ALB request count per target);
* predictive (seasonal forecast of 7 earlier days, 140 s ahead, margin 10%)
  plus target tracking on CPU 60%.

The SLO: p99 at most 1,000 ms and at most 0.1% of requests dropped (shed,
timed out after 5 s, or lost).

**Failures.** A metrics outage during the daily climb (missing data read as
zero against a frozen scaler), a bad deploy whose instances never pass
readiness (without and with the launch breaker), and a thundering herd of
cold caches: load triples within 30 s, target tracking on backlog takes the
fleet from 8 to its maximum in one step, and the new instances' cache misses
swamp a database that serves 25 misses per second (all at once, against slow
start and a step limit).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math

from autoscaler.controller import ControllerConfig
from autoscaler.engine import DbConfig, SimConfig, run
from autoscaler.fleet import FleetConfig
from autoscaler.policies import (
    FixedPolicy,
    PredictivePolicy,
    SeasonalForecaster,
    StepPolicy,
    TargetTrackingPolicy,
    ThresholdPolicy,
)
from autoscaler.workload import day_history, daily, flash, ramp, steady

HORIZON_S = 1800.0
RPS_PER_INSTANCE = 10.0       # at 100% CPU
TARGET_CPU = 0.6
SLO = {"p99_ms": 1000.0, "max_drop_rate": 0.001}

SHAPES = {
    "steady": (steady(30), 30.0),
    "daily": (daily(10, 60, HORIZON_S), 60.0),
    "flash": (flash(20, 10, 600, rise_s=30, hold_s=300, fall_s=60), 200.0),
    "ramp": (ramp(15, 90, HORIZON_S), 90.0),
}
HISTORY_SHAPES = {  # what the 7 earlier days looked like (the flash happened only today)
    "steady": steady(30),
    "daily": daily(10, 60, HORIZON_S),
    "flash": steady(20),
    "ramp": ramp(15, 90, HORIZON_S),
}


def fleet_config(**kw) -> FleetConfig:
    """The fleet of the load test (keyword arguments override)."""
    base = dict(min_size=2, max_size=40, boot_s=60.0, app_start_s=10.0, probe_period_s=10.0, warmup_s=60.0,
                slots=2, cores=2.0, drain_timeout_s=30.0)
    base.update(kw)
    return FleetConfig(**base)


def start_size(shape, n_min: int = 2) -> int:
    """What target tracking at 60% would run at t = 0."""
    return max(n_min, math.ceil(shape(0) / (RPS_PER_INSTANCE * TARGET_CPU)))


def forecaster_for(key: str, seed: int = 11) -> SeasonalForecaster:
    """A seasonal forecaster fitted on 7 earlier days of the shape's history."""
    points = day_history(HISTORY_SHAPES[key], HORIZON_S, days=7, bucket_s=60.0, seed=seed)
    return SeasonalForecaster(HORIZON_S, 60.0).fit(points)


def policy_runs(key: str) -> list[SimConfig]:
    """The six policies for one shape."""
    shape, peak = SHAPES[key]
    n0 = start_size(shape)
    fixed_n = math.ceil(peak / (RPS_PER_INSTANCE * TARGET_CPU))
    cpu60 = TargetTrackingPolicy("cpu", TARGET_CPU)
    rows = [
        ("fixed for the peak", FixedPolicy(fixed_n), ControllerConfig(), fixed_n),
        ("threshold CPU 70/30, cooldown 300 s", ThresholdPolicy("cpu", 0.70, 0.30, 1),
         ControllerConfig(cooldown_s=300.0, down_window_s=0.0), n0),
        ("step CPU, cooldown 60 s", StepPolicy("cpu"), ControllerConfig(cooldown_s=60.0, down_window_s=0.0,
                                                                         max_up=None), n0),
        ("target CPU 60%", cpu60, ControllerConfig(), n0),
        ("target 6 req/s per instance", TargetTrackingPolicy("rps", RPS_PER_INSTANCE * TARGET_CPU),
         ControllerConfig(), n0),
        ("predictive + target CPU 60%", PredictivePolicy(forecaster_for(key), RPS_PER_INSTANCE * TARGET_CPU,
                                                         lead_s=140.0, margin=1.1, reactive=cpu60),
         ControllerConfig(), n0),
    ]
    return [SimConfig(name=label, shape=shape, policy=pol, horizon_s=HORIZON_S, fleet=fleet_config(initial=n),
                      controller=ctl, seed=7, series_every_s=30.0 if key == "flash" else 0.0)
            for label, pol, ctl, n in rows]


def meets_slo(r: dict) -> bool:
    return r["latency_ms"]["p99"] <= SLO["p99_ms"] and r["drop_rate"] <= SLO["max_drop_rate"]


def _row(r: dict, keep_series: bool = False) -> dict:
    out = {k: v for k, v in r.items() if k != "series" or keep_series}
    out["meets_slo"] = meets_slo(r)
    return out


def failure_runs() -> dict[str, list[SimConfig]]:
    """Three failures, each without and with its mitigation (and a run without the failure)."""
    cpu60 = TargetTrackingPolicy("cpu", TARGET_CPU)
    day, _ = SHAPES["daily"]
    rmp, _ = SHAPES["ramp"]
    step3 = flash(30, 3, 600, rise_s=30, hold_s=900, fall_s=60)
    outage = (600.0, 1100.0)
    herd_db = DbConfig(miss_cost_s=0.05, capacity_per_s=25.0, warm_miss=0.05)
    backlog = TargetTrackingPolicy("backlog", 1.2)
    return {
        "metrics_outage": [
            SimConfig("no outage", day, cpu60, HORIZON_S, fleet=fleet_config(initial=2), seed=7),
            SimConfig("outage, missing data read as 0", day, cpu60, HORIZON_S, fleet=fleet_config(initial=2),
                      controller=ControllerConfig(on_missing="zero"), outage=outage, seed=7),
            SimConfig("outage, scaler freezes", day, cpu60, HORIZON_S, fleet=fleet_config(initial=2),
                      controller=ControllerConfig(on_missing="freeze"), outage=outage, seed=7),
        ],
        "bad_deploy": [
            SimConfig("no bad deploy", rmp, cpu60, HORIZON_S, fleet=fleet_config(initial=3), seed=7),
            SimConfig("bad deploy, keeps launching", rmp, cpu60, HORIZON_S,
                      fleet=fleet_config(initial=3, breaker=False, launch_timeout_s=120.0),
                      bad_deploy_at=200.0, rollback_at=1100.0, seed=7),
            SimConfig("bad deploy, launch breaker", rmp, cpu60, HORIZON_S,
                      fleet=fleet_config(initial=3, breaker=True, launch_timeout_s=120.0),
                      bad_deploy_at=200.0, rollback_at=1100.0, seed=7),
        ],
        "cold_cache_herd": [
            SimConfig("all at once, no slow start", step3, backlog, HORIZON_S,
                      fleet=fleet_config(initial=5, slow_start=False), controller=ControllerConfig(max_up=None),
                      db=herd_db, seed=7),
            SimConfig("all at once, slow start", step3, backlog, HORIZON_S,
                      fleet=fleet_config(initial=5, slow_start=True), controller=ControllerConfig(max_up=None),
                      db=herd_db, seed=7),
            SimConfig("+max(2, 50%) a step, slow start", step3, backlog, HORIZON_S,
                      fleet=fleet_config(initial=5, slow_start=True), controller=ControllerConfig(max_up=(2, 0.5)),
                      db=herd_db, seed=7),
        ],
    }


def run_all() -> dict:
    """Every table of the load simulation (deterministic)."""
    shapes = {}
    for key, (shape, peak) in SHAPES.items():
        shapes[key] = {"describe": shape.describe, "peak_rps": peak,
                       "runs": [_row(run(c), keep_series=(key == "flash")) for c in policy_runs(key)]}
    failures = {name: [_row(run(c)) for c in cfgs] for name, cfgs in failure_runs().items()}
    return {
        "setup": {"horizon_s": HORIZON_S, "rps_per_instance_at_100pct": RPS_PER_INSTANCE, "min": 2, "max": 40,
                  "time_to_ready_s": fleet_config().time_to_ready_s, "warmup_s": 60.0, "scrape_s": 15.0,
                  "window_s": 60.0, "interval_s": 15.0, "deadline_s": 5.0, "queue_limit": 1000, "slo": SLO},
        "shapes": shapes,
        "failures": failures,
    }
