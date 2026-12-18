"""The six worked examples. Each returns plain data: ``make golden`` writes it to JSON.

1. :func:`decisions`: the policies' arithmetic by hand (the HPA formula,
   tolerance, not-ready instances, CPU saturating, threshold and step
   rules), the stabilisation windows on a scripted series, and the first
   decisions of two controllers on the flash spike.
2. :func:`metric_choice`: IO-bound work, where CPU stays at 10% while the
   worker slots are full: CPU, in flight, backlog, requests per instance
   and latency as the scaling signal.
3. :func:`stabilization`: flapping with no tolerance and no window, slow
   scale-in with a 30-minute window, slow scale-up with an up window.
4. :func:`predictive_scheduled`: the seasonal forecast against the day it
   predicts, predictive against reactive on the daily shape, and a
   scheduled floor for a flash spike that is known in advance.
5. :func:`limits_and_scale_in`: min and max, what happens above max
   (queueing, then shedding), connection draining against killing in-flight
   work, and compare-and-set on ``desired`` against a blind write.
6. :func:`partitions`: a consumer group on a partitioned log: idle
   consumers above the partition count, rebalance pauses (eager against
   cooperative), a hot partition.

Every example runs on a virtual clock, so the output is the same on every
machine.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math

from autoscaler.clock import FakeClock
from autoscaler.controller import Controller, ControllerConfig
from autoscaler.engine import SimConfig, run
from autoscaler.fleet import Conflict, Fleet, FleetConfig
from autoscaler.partitions import GroupConfig, simulate, throughput_table
from autoscaler.policies import (
    Policy,
    PredictivePolicy,
    Recommendation,
    ScheduledPolicy,
    StepPolicy,
    TargetTrackingPolicy,
    ThresholdPolicy,
    View,
)
from autoscaler.signals import Aggregate
from autoscaler.simulation import HORIZON_S, SHAPES, fleet_config, forecaster_for
from autoscaler.workload import IO_BOUND, RequestProfile, daily, flash, noisy

SIM_KEYS = ("requests", "served", "shed", "timed_out", "lost", "dropped", "drop_rate", "latency_ms",
            "instance_hours", "mean_ready", "peak_ready", "max_queue", "scale_events", "launches",
            "never_ready_hours", "max_cpu")


def _sim(r: dict, *extra: str) -> dict:
    return {k: r[k] for k in (*SIM_KEYS, *extra)}


def _agg(ready: int, cpu: float = 0.0, rps: float = 0.0, p95: float | None = None) -> Aggregate:
    """A hand-made metrics window: ``ready`` instances at ``cpu`` utilisation, ``rps`` requests/s per instance."""
    totals = (cpu * ready, 0.0, 0.0, rps * ready)
    return Aggregate(0.0, 0.0, 4, ready, cpu, 0.0, 0.0, 0.0, p95, rps, totals)


# ---------------------------------------------------------------------------
# 1. decisions
# ---------------------------------------------------------------------------
class _Scripted(Policy):
    """Returns a fixed series of recommendations, one per decision."""

    name = "scripted"

    def __init__(self, values: list[int]) -> None:
        self.values, self.i = values, 0

    def recommend(self, view: View) -> Recommendation:
        v = self.values[min(self.i, len(self.values) - 1)]
        self.i += 1
        return Recommendation(v, "scripted")


class _FreshPipeline:
    """A metrics pipeline that always has a fresh window (the stabilisation example ignores metrics)."""

    def __init__(self, clock) -> None:
        self.clock = clock

    def read(self, now=None):
        return Aggregate(self.clock.now(), 0.0, 4, 1, 0.5, 0, 0, 0, None, 0)


def _stabilise(values: list[int], up_window: float, down_window: float) -> list[dict]:
    clock = FakeClock(0)
    fleet = Fleet(clock, FleetConfig(min_size=1, max_size=20, initial=5))
    ctl = Controller(clock, fleet, _FreshPipeline(clock), _Scripted(values),
                     ControllerConfig(interval_s=15, up_window_s=up_window, down_window_s=down_window, max_up=None))
    out = []
    for _ in values:
        clock.advance(15)
        d = ctl.step()
        out.append({"t": int(d.t), "recommended": d.recommended, "desired": d.desired_after})
    return out


def decisions() -> dict:
    """The arithmetic of every policy, the stabilisation windows, and two real traces."""
    tt = TargetTrackingPolicy("cpu", 0.6)
    cases = []

    def case(label: str, policy: Policy, desired: int, active: int, agg: Aggregate) -> None:
        r = policy.recommend(View(0.0, desired, active, agg.ready, 2, 40, agg))
        cases.append({"case": label, "policy": policy.name, "desired_before": desired, "ready": agg.ready,
                      "active": active, "recommended": r.desired, "reason": r.reason})

    case("4 ready at 90% CPU", tt, 4, 4, _agg(4, cpu=0.90))
    case("4 ready at 63% CPU (inside the 10% band)", tt, 4, 4, _agg(4, cpu=0.63))
    case("4 ready at 20% CPU", tt, 4, 4, _agg(4, cpu=0.20))
    case("6 ready at 90% CPU, 4 more booting", tt, 10, 10, _agg(6, cpu=0.90))
    case("4 ready at 100% CPU, demand 3x their capacity", tt, 4, 4, _agg(4, cpu=1.0, rps=30.0))
    case("same, scaling on 6 req/s per instance", TargetTrackingPolicy("rps", 6.0), 4, 4, _agg(4, cpu=1.0, rps=30.0))
    case("4 ready, p95 0.9 s, target 0.6 s", TargetTrackingPolicy("latency", 0.6), 4, 4, _agg(4, p95=0.9))
    rules = []
    th, st = ThresholdPolicy("cpu", 0.70, 0.30, 1), StepPolicy("cpu")
    for cpu in (0.20, 0.50, 0.72, 0.88, 0.97):
        agg = _agg(10, cpu=cpu)
        view = View(0.0, 10, 10, 10, 2, 40, agg)
        rules.append({"cpu": cpu, "threshold": th.recommend(view).desired, "step": st.recommend(view).desired,
                      "target_60": tt.recommend(view).desired})
    script = [5, 9, 9, 6, 4, 4, 4, 4, 7, 3, 3, 3]
    stab = {
        "recommendations": script,
        "no windows": _stabilise(script, 0, 0),
        "down window 60 s": _stabilise(script, 0, 60),
        "up window 30 s, down window 60 s": _stabilise(script, 30, 60),
    }
    shape, _ = SHAPES["flash"]
    traces = {}
    for label, pol in (("target CPU 60%", TargetTrackingPolicy("cpu", 0.6)),
                       ("target 6 req/s per instance", TargetTrackingPolicy("rps", 6.0))):
        r = run(SimConfig(label, shape, pol, HORIZON_S, fleet=fleet_config(initial=4), seed=7, trace=(600, 780)))
        traces[label] = [{"t": d["t"], "value": d["value"], "recommended": d["recommended"], "from": d["from"],
                          "to": d["to"], "action": d["action"]} for d in r["trace"]]
    return {"target_tracking": cases, "rules_at_10_instances": rules, "stabilisation": stab,
            "flash_traces": traces}


# ---------------------------------------------------------------------------
# 2. metric choice
# ---------------------------------------------------------------------------
def metric_choice() -> dict:
    """IO-bound work (10 ms CPU, 390 ms waiting, 8 slots): which signal sees the load?"""
    shape = daily(20, 120, HORIZON_S)
    fleet = dict(slots=8, cores=2.0)
    rows = [
        ("target CPU 60%", TargetTrackingPolicy("cpu", 0.6)),
        ("threshold CPU 70/30", ThresholdPolicy("cpu", 0.70, 0.30, 1)),
        ("target in flight 4.8 (60% of 8 slots)", TargetTrackingPolicy("in_flight", 4.8)),
        ("target backlog 4.8", TargetTrackingPolicy("backlog", 4.8)),
        ("target 12 req/s per instance", TargetTrackingPolicy("rps", 12.0)),
        ("target p95 latency 0.6 s (below the floor)", TargetTrackingPolicy("latency", 0.6)),
        ("target p95 latency 1.0 s", TargetTrackingPolicy("latency", 1.0)),
    ]
    out = []
    for label, pol in rows:
        r = run(SimConfig(label, shape, pol, HORIZON_S, profile=IO_BOUND, fleet=fleet_config(initial=2, **fleet),
                          seed=7))
        out.append({"policy": label, **_sim(r)})
    return {"workload": {"shape": shape.describe, "cpu_s": IO_BOUND.cpu_s, "io_s": IO_BOUND.io_s, "slots": 8,
                         "cores": 2, "rps_per_instance_at_full_slots": round(8 / IO_BOUND.mean_s, 1),
                         "cpu_at_full_slots": round(8 / IO_BOUND.mean_s * IO_BOUND.cpu_s / 2, 3)},
            "runs": out}


# ---------------------------------------------------------------------------
# 3. stabilisation
# ---------------------------------------------------------------------------
def stabilization() -> dict:
    """Noisy traffic with a 2x bump: flapping, balance, slow scale-in, slow scale-up."""
    shape = noisy(flash(30, 2, 600, rise_s=60, hold_s=420, fall_s=120), sigma=0.25, every_s=20, seed=5)
    rows = [
        ("tolerance 0, no windows", 0.0, ControllerConfig(down_window_s=0)),
        ("tolerance 10%, no windows", 0.1, ControllerConfig(down_window_s=0)),
        ("tolerance 10%, down window 60 s", 0.1, ControllerConfig(down_window_s=60)),
        ("tolerance 10%, down window 300 s", 0.1, ControllerConfig(down_window_s=300)),
        ("tolerance 10%, down window 1800 s", 0.1, ControllerConfig(down_window_s=1800)),
        ("tolerance 10%, up 300 s, down 300 s", 0.1, ControllerConfig(up_window_s=300, down_window_s=300)),
    ]
    out = []
    for label, tol, ctl in rows:
        r = run(SimConfig(label, shape, TargetTrackingPolicy("rps", 6.0, tolerance=tol), HORIZON_S,
                          fleet=fleet_config(initial=5), controller=ctl, seed=7))
        out.append({"config": label, **_sim(r)})
    return {"shape": shape.describe, "policy": "target 6 req/s per instance", "runs": out}


# ---------------------------------------------------------------------------
# 4. predictive and scheduled
# ---------------------------------------------------------------------------
def predictive_scheduled() -> dict:
    """The forecast, predictive scaling on the daily shape, a scheduled floor for a known spike."""
    shape, _ = SHAPES["daily"]
    fc = forecaster_for("daily")
    hours = []
    for h in range(12):  # the compressed day in 12 "two-hour" blocks of 150 s
        t0 = h * 150.0
        actual = sum(shape(t0 + s) for s in range(150)) / 150
        forecast = sum(fc.forecast(t0 + s) for s in range(150)) / 150
        hours.append({"block": h, "actual_rps": round(actual, 1), "forecast_rps": round(forecast, 1)})
    mape = sum(abs(x["forecast_rps"] - x["actual_rps"]) / x["actual_rps"] for x in hours) / len(hours)
    cpu60 = TargetTrackingPolicy("cpu", 0.6)
    runs = []
    for boot, label, pol in (
            (60.0, "reactive: target CPU 60%", cpu60),
            (60.0, "predictive, margin 0%, lead 140 s", PredictivePolicy(fc, 6.0, 140.0, 1.0, cpu60)),
            (60.0, "predictive, margin 10%, lead 140 s", PredictivePolicy(fc, 6.0, 140.0, 1.1, cpu60)),
            (60.0, "predictive, margin 10%, no lead", PredictivePolicy(fc, 6.0, 0.0, 1.1, cpu60)),
            (60.0, "predictive alone, margin 10%", PredictivePolicy(fc, 6.0, 140.0, 1.1, None)),
            (240.0, "reactive: target CPU 60%", cpu60),
            (240.0, "predictive, margin 10%, lead 320 s", PredictivePolicy(fc, 6.0, 320.0, 1.1, cpu60))):
        r = run(SimConfig(label, shape, pol, HORIZON_S, fleet=fleet_config(initial=2, boot_s=boot), seed=7))
        runs.append({"policy": label, "boot_s": boot, **_sim(r)})
    fshape, peak = SHAPES["flash"]
    need = math.ceil(peak / 6.0)
    rps6 = TargetTrackingPolicy("rps", 6.0)
    sched = []
    for label, pol in (
            ("reactive: target 6 req/s per instance", rps6),
            (f"scheduled floor {need} from 450 s to 990 s", ScheduledPolicy([(450.0, 990.0, need)], rps6)),
            (f"scheduled floor {need} from 600 s (the event time)", ScheduledPolicy([(600.0, 990.0, need)], rps6))):
        r = run(SimConfig(label, fshape, pol, HORIZON_S, fleet=fleet_config(initial=4), seed=7))
        sched.append({"policy": label, **_sim(r)})
    return {"forecast": {"history_days": 7, "bucket_s": 60, "blocks": hours, "mape": round(mape, 3)},
            "daily": runs, "flash_known_in_advance": {"needed_at_peak": need, "runs": sched}}


# ---------------------------------------------------------------------------
# 5. limits and scale-in
# ---------------------------------------------------------------------------
def _drain_case(label: str, drain: bool, timeout: float) -> dict:
    """Long requests (about 10 s) on a fleet whose load halves: what scale-in does to the work in flight."""
    shape = flash(30, 0.5, 600, rise_s=60, hold_s=10_000)
    prof = RequestProfile(cpu_s=0.05, io_s=9.95, jitter=0.3)
    r = run(SimConfig(label, shape, TargetTrackingPolicy("in_flight", 12.0), HORIZON_S, profile=prof,
                      fleet=fleet_config(initial=25, slots=20, drain=drain, drain_timeout_s=timeout), seed=7,
                      deadline_s=30.0))
    return {"config": label, **_sim(r)}


def _cas_race(use_cas: bool) -> dict:
    """Two controller replicas: B read the size before a spike, A scales up, then B writes its stale answer."""
    clock = FakeClock(0)
    fleet = Fleet(clock, FleetConfig(min_size=2, max_size=40, initial=4))
    steps = []
    gen_b, seen_b = fleet.generation, fleet.desired          # B reads (gen 0, 4); its metrics say 3
    gen_a = fleet.generation                                  # A reads too; its metrics say 12
    fleet.set_desired(12, expected_generation=gen_a if use_cas else None, actor="controller A")
    steps.append({"writer": "controller A", "read_generation": gen_a, "wrote": 12, "result": "ok",
                  "desired": fleet.desired})
    try:
        fleet.set_desired(3, expected_generation=gen_b if use_cas else None, actor="controller B")
        steps.append({"writer": "controller B (stale)", "read_generation": gen_b, "wrote": 3, "result": "ok",
                      "desired": fleet.desired})
    except Conflict as err:
        steps.append({"writer": "controller B (stale)", "read_generation": gen_b, "wrote": 3,
                      "result": f"conflict: {err}", "desired": fleet.desired})
    return {"compare_and_set": use_cas, "b_read_desired": seen_b, "steps": steps, "final_desired": fleet.desired,
            "launched": fleet.active - 4 if fleet.active > 4 else 0}


def limits_and_scale_in() -> dict:
    """min and max, above max, draining, compare-and-set."""
    clock = FakeClock(0)
    fleet = Fleet(clock, FleetConfig(min_size=2, max_size=40, initial=4))
    clamps = [{"asked": n, "set": fleet.set_desired(n)} for n in (0, 1, 7, 99)]
    fshape, _ = SHAPES["flash"]
    caps = []
    for mx, qlimit in ((12, 1000), (12, 120), (24, 1000), (40, 1000)):
        r = run(SimConfig(f"max {mx}", fshape, TargetTrackingPolicy("rps", 6.0), HORIZON_S,
                          fleet=fleet_config(initial=4, max_size=mx), queue_limit=qlimit, seed=7))
        caps.append({"max": mx, "queue_limit": qlimit, "queue_seconds_at_max": round(qlimit / (mx * 10.0), 1),
                     **_sim(r)})
    drains = [_drain_case("kill at once (no draining)", False, 0.0),
              _drain_case("drain, timeout 5 s", True, 5.0),
              _drain_case("drain, timeout 60 s", True, 60.0)]
    victims = Fleet(FakeClock(0), FleetConfig(min_size=1, max_size=10, initial=4))
    for i, busy in zip(victims.ready, (3, 0, 1, 0)):
        i.busy = busy
    victims.set_desired(6)                                      # two more, still booting
    victims.set_desired(3)                                      # remove three: which ones?
    chosen = {i.id: i.state for i in victims.instances.values()}
    return {"clamp_min_2_max_40": clamps, "above_max": caps, "draining": drains,
            "victims": {"before": "4 ready (busy 3, 0, 1, 0) and 2 booting; desired 6 -> 3", "after": chosen},
            "lost_update": {"blind write": _cas_race(False), "compare-and-set": _cas_race(True)}}


# ---------------------------------------------------------------------------
# 6. partitions
# ---------------------------------------------------------------------------
def partitions() -> dict:
    """A consumer group on 12 partitions: the ceiling, idle consumers, rebalances, a hot partition."""
    base = dict(base_rate=480.0, burst_factor=3.0, burst=(300.0, 900.0), capacity=100.0)
    runs = [simulate(GroupConfig(name, **base, **kw)) for name, kw in (
        ("12 partitions, max 12 consumers", dict(partitions=12, max_consumers=12)),
        ("12 partitions, max 24 consumers", dict(partitions=12, max_consumers=24)),
        ("24 partitions, max 24 consumers", dict(partitions=24, max_consumers=24)),
        ("12 partitions, eager, no down window", dict(partitions=12, down_window_s=0)),
        ("12 partitions, cooperative, no down window", dict(partitions=12, down_window_s=0, protocol="cooperative")),
        ("12 partitions, cooperative, down window 300 s", dict(partitions=12, protocol="cooperative")),
        ("12 partitions, 20% of keys on partition 0", dict(partitions=12, hot_share=0.2)),
    )]
    return {"workload": {"base_msgs_per_s": base["base_rate"], "burst": "3x from 300 s to 900 s",
                         "consumer_capacity_msgs_per_s": base["capacity"], "lag_per_consumer": 1000,
                         "rebalance_pause_s": 5, "consumer_boot_s": 30},
            "uniform_load_ceiling": throughput_table(12, [3, 4, 6, 8, 12, 16, 24], 100.0),
            "runs": runs}
