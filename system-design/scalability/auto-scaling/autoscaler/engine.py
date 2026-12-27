"""A discrete-event simulation that drives the real fleet, metrics pipeline and controller.

Nothing in here decides how to scale: :class:`~autoscaler.fleet.Fleet`,
:class:`~autoscaler.signals.MetricsPipeline` and
:class:`~autoscaler.controller.Controller` are the same classes the live
HTTP service runs. The engine only plays the world around them on a virtual
clock:

* **arrivals**: Poisson, one second at a time, at the rate of the shape;
* **a load balancer queue** in front of the fleet: a request starts on the
  ready instance with the most free share of its slots; if none has a free
  slot it waits in a FIFO queue of ``queue_limit`` (beyond that it is
  **shed** at once, a 503), and a request that waited longer than
  ``deadline_s`` has **timed out** (the client gave up);
* **service time** = CPU + IO (lognormal jitter) + a cache-miss penalty on a
  cold instance: each miss is a database read that costs ``miss_cost_s``
  plus the database's own queueing when misses exceed its capacity (the
  thundering herd of cold caches after a big scale-out);
* **lost** requests: running on an instance that was terminated under them
  (scale-in without draining, or a drain that timed out);
* **failures** at fixed times: a metrics pipeline outage, a bad deploy (new
  instances never pass readiness) and its rollback.

Every second the fleet advances its lifecycle, the pipeline scrapes when due
and the controller runs when due. The run reports cost (instance-hours,
booting and draining instances included), latency p50/p95/p99 of the
requests served, drops by cause and scale events: the same numbers on every
machine.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import copy
import heapq
import math
import random
from collections import deque
from dataclasses import dataclass, field

from autoscaler.controller import Controller, ControllerConfig
from autoscaler.fleet import Fleet, FleetConfig
from autoscaler.policies import Policy
from autoscaler.signals import MetricsPipeline, percentile
from autoscaler.workload import CPU_BOUND, RequestProfile, Shape


class SimClock:
    """The engine's clock: a plain attribute (no lock), set by the event loop."""

    __slots__ = ("t",)

    def __init__(self, t: float = 0.0) -> None:
        self.t = t

    def now(self) -> float:
        return self.t


@dataclass
class DbConfig:
    """The shared database behind the instances' local caches."""

    miss_cost_s: float = 0.05            # one read when the local cache misses
    capacity_per_s: float = 1e9          # misses per second before reads start to queue
    warm_miss: float = 0.0               # share of reads that miss even a warm cache


@dataclass
class SimConfig:
    """One run: workload, fleet, policy, controller, pipeline, failures."""

    name: str
    shape: Shape
    policy: Policy
    horizon_s: float = 1800.0
    profile: RequestProfile = CPU_BOUND
    fleet: FleetConfig = field(default_factory=FleetConfig)
    controller: ControllerConfig = field(default_factory=ControllerConfig)
    scrape_s: float = 15.0
    window_s: float = 60.0
    lag_s: float = 0.0
    queue_limit: int = 1000
    deadline_s: float = 5.0
    db: DbConfig = field(default_factory=DbConfig)
    outage: tuple[float, float] | None = None       # metrics pipeline down in [start, end)
    bad_deploy_at: float | None = None              # from then on, new instances fail readiness
    rollback_at: float | None = None                # the bad deploy is rolled back
    seed: int = 1
    series_every_s: float = 0.0                     # 0: no time series in the result
    trace: tuple[float, float] | None = None        # keep the controller's decisions in [start, end]


def run(cfg: SimConfig) -> dict:
    """Simulate one configuration; returns plain data (JSON-friendly)."""
    clock = SimClock(0.0)
    fleet = Fleet(clock, copy.deepcopy(cfg.fleet))
    pipeline = MetricsPipeline(clock, cfg.scrape_s, cfg.window_s, cfg.lag_s)
    controller = Controller(clock, fleet, pipeline, cfg.policy, cfg.controller)
    rng = random.Random(cfg.seed)
    sigma = cfg.profile.jitter
    mu = -sigma * sigma / 2
    cpu_s, io_s = cfg.profile.cpu_s, cfg.profile.io_s
    deadline, qlimit = cfg.deadline_s, cfg.queue_limit
    miss_cost, db_cap, warm_miss = cfg.db.miss_cost_s, cfg.db.capacity_per_s, cfg.db.warm_miss
    horizon = cfg.horizon_s

    heap: list = []
    queue: deque = deque()
    latencies: list[float] = []
    window_lat: list[float] = []
    stats = {"arrivals": 0, "shed": 0, "timed_out": 0, "lost": 0, "max_queue": 0, "peak_ready": fleet.ready_count,
             "peak_desired": fleet.desired, "db_peak_wait_s": 0.0, "max_cpu": 0.0}
    arrivals_window = 0
    db_misses = 0.0
    db_backlog = 0.0
    db_wait = 0.0
    seq = 0
    series = []
    instance_seconds_at_horizon = None
    ready_seconds = 0.0
    lognorm = rng.lognormvariate
    expo = rng.expovariate
    push, pop = heapq.heappush, heapq.heappop
    pick, start, miss_share = fleet.pick, fleet.start, fleet.miss_share

    def dispatch(now: float) -> None:
        nonlocal seq, db_misses
        while queue:
            inst = pick()
            if inst is None:
                return
            arrived, cpu, io = queue.popleft()
            if now - arrived > deadline:
                stats["timed_out"] += 1
                continue
            miss = warm_miss + (1.0 - warm_miss) * miss_share(inst)
            svc = cpu + io
            if miss:
                db_misses += miss
                svc += miss * (miss_cost + db_wait)
            start(inst, cpu, svc)
            seq += 1
            push(heap, (now + svc, seq, inst, arrived))

    tick_s = 1.0
    next_tick = 0.0
    t_arr = math.inf
    rate = 0.0
    end_limit = horizon + deadline + 600.0
    while True:
        tc = heap[0][0] if heap else math.inf
        if next_tick <= t_arr and next_tick <= tc:
            now = next_tick
            if now > horizon and not heap and not queue:
                break
            if now > end_limit:
                break
            clock.t = now
            # -- once a second: failures, lifecycle, database, scrape, controller ------
            if cfg.bad_deploy_at is not None and now == cfg.bad_deploy_at:
                fleet.deploy("v2", healthy=False)
            if cfg.rollback_at is not None and now == cfg.rollback_at:
                fleet.deploy("v1", healthy=True)
            if cfg.outage is not None:
                pipeline.outage = cfg.outage[0] <= now < cfg.outage[1]
            fleet.tick()
            db_backlog = max(0.0, db_backlog + db_misses - db_cap * tick_s)
            db_misses = 0.0
            db_wait = db_backlog / db_cap
            if db_wait > stats["db_peak_wait_s"]:
                stats["db_peak_wait_s"] = db_wait
            if pipeline.due(now):
                s = pipeline.scrape(fleet, len(queue), window_lat, arrivals_window)
                if s is not None and s.cpu > stats["max_cpu"]:
                    stats["max_cpu"] = s.cpu
                window_lat = []
                arrivals_window = 0
            if controller.due(now):
                controller.step()
            if now <= horizon:
                ready_seconds += fleet.ready_count * tick_s
                stats["peak_ready"] = max(stats["peak_ready"], fleet.ready_count)
                stats["peak_desired"] = max(stats["peak_desired"], fleet.desired)
                if cfg.series_every_s and now % cfg.series_every_s == 0:
                    series.append([int(now), round(cfg.shape(now), 1), fleet.ready_count, fleet.desired, len(queue)])
            if instance_seconds_at_horizon is None and now >= horizon:
                instance_seconds_at_horizon = fleet.instance_seconds
            dispatch(now)
            next_tick = now + tick_s
            rate = cfg.shape(now) if now < horizon else 0.0
            t_arr = now + expo(rate) if rate > 0 else math.inf  # past next_tick: the tick redraws it
        elif tc <= t_arr:
            now, _, inst, arrived = pop(heap)
            clock.t = now
            if fleet.finish(inst):
                lat = now - arrived
                latencies.append(lat)
                window_lat.append(lat)
                if queue:
                    dispatch(now)
            else:
                stats["lost"] += 1
        else:
            now = t_arr
            clock.t = now
            stats["arrivals"] += 1
            arrivals_window += 1
            f = lognorm(mu, sigma)
            cpu, io = cpu_s * f, io_s * f
            if queue:
                if len(queue) >= qlimit:
                    stats["shed"] += 1
                else:
                    queue.append((now, cpu, io))
                    if len(queue) > stats["max_queue"]:
                        stats["max_queue"] = len(queue)
            else:
                queue.append((now, cpu, io))
                dispatch(now)
                if len(queue) > stats["max_queue"]:
                    stats["max_queue"] = len(queue)
            t_arr = now + expo(rate)  # memoryless: if it falls past the next tick, the tick redraws it
    stats["timed_out"] += len(queue)
    latencies.sort()
    served = len(latencies)
    dropped = stats["shed"] + stats["timed_out"] + stats["lost"]
    ev = list(fleet.events)
    reversals = sum(1 for a, b in zip(ev, ev[1:]) if a.direction != b.direction)
    inst_s = instance_seconds_at_horizon if instance_seconds_at_horizon is not None else fleet.instance_seconds
    return {
        "name": cfg.name,
        "policy": cfg.policy.name,
        "requests": stats["arrivals"],
        "served": served,
        "shed": stats["shed"],
        "timed_out": stats["timed_out"],
        "lost": stats["lost"],
        "dropped": dropped,
        "drop_rate": round(dropped / stats["arrivals"], 5) if stats["arrivals"] else 0.0,
        "latency_ms": {f"p{q}": round(percentile(latencies, q / 100) * 1000, 1) for q in (50, 95, 99)},
        "instance_hours": round(inst_s / 3600, 3),
        "mean_ready": round(ready_seconds / max(1.0, horizon + tick_s), 2),
        "peak_ready": stats["peak_ready"],
        "peak_desired": stats["peak_desired"],
        "max_queue": stats["max_queue"],
        "scale_events": {"up": sum(e.direction == "up" for e in ev), "down": sum(e.direction == "down" for e in ev),
                         "reversals": reversals},
        "launches": fleet.launches,
        "failed_launches": fleet.failed_launches,
        "never_ready_hours": round(fleet.never_ready_seconds / 3600, 3),
        "decisions": dict(sorted(controller.counts.items())),
        "max_cpu": round(stats["max_cpu"], 3),
        "db_peak_wait_s": round(stats["db_peak_wait_s"], 2),
        "series": series,
        "trace": [d.view() for d in controller.decisions if cfg.trace and cfg.trace[0] <= d.t <= cfg.trace[1]],
    }
