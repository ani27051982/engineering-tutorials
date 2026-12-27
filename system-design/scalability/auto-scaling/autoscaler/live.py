"""The live service: the same fleet, pipeline and controller on the wall clock, doing real work.

``make run`` serves this behind :mod:`autoscaler.http_api`. Each simulated
instance has worker slots; a request (``POST /work``) waits in a FIFO queue
until a ready instance has a free slot, then really works: it hashes a
buffer ``hash_rounds`` times (CPU, measured with ``time.thread_time``) and
sleeps ``io_ms`` (a database or downstream call; twice as long while the
instance's cache is cold). A background thread runs the fleet's lifecycle,
scrapes metrics and runs the controller, with delays scaled down so a burst
scales up and back down within seconds:

* boot 1 s, readiness after 0.2 s more, warm-up 1 s, drain up to 15 s (the
  longest request the API takes waits 5 s, twice that on a cold instance);
* a scrape every 0.5 s, a 1 s window, a decision every 0.5 s;
* scale-down stabilisation 5 s; target tracking on backlog per instance
  (queued + in flight) of 2 with 4 slots each, 1 to 10 instances.

Requests that find the queue full are shed (503); a request that waited
longer than ``deadline_s`` times out (503); a request on an instance that
was terminated under it is lost (503). Everything is counted on
``/metrics`` and logged as JSON lines with the request id.

A slot counts as busy while its request runs, not when it ends: a request
longer than the metric's window would otherwise read as no load for as long
as it lasts. (CPU seconds are measured by the worker thread itself and are
known only at the end.) An exception in one pass of the control loop is
logged and the loop goes on; when no pass has succeeded for
``stalled_after_s`` seconds, :meth:`LiveService.stalled` turns true and
``/health`` answers 503.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import copy
import hashlib
import itertools
import logging
import threading
import time
from collections import deque
from dataclasses import dataclass, field

from autoscaler.clock import SystemClock
from autoscaler.controller import Controller, ControllerConfig, Decision
from autoscaler.fleet import BOOTING, DRAINING, READY, STARTING, Fleet, FleetConfig
from autoscaler.metrics import Registry, log_event
from autoscaler.policies import TargetTrackingPolicy
from autoscaler.signals import MetricsPipeline

LOGGER = logging.getLogger("autoscaler.live")

LATENCY_BUCKETS = (0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0)


class Rejected(Exception):
    """A request that was not served: ``reason`` is shed, timed_out or lost."""

    def __init__(self, reason: str, detail: str = "") -> None:
        super().__init__(detail or reason)
        self.reason = reason


class TooManyLoads(Exception):
    """``POST /load`` while the maximum number of background bursts is still running."""


class ConfigConflict(Exception):
    """``PUT /config`` named a generation that is no longer current."""


@dataclass
class LiveConfig:
    """Wall-clock settings, scaled down so a demo burst takes seconds."""

    fleet: FleetConfig = field(default_factory=lambda: FleetConfig(
        min_size=1, max_size=10, boot_s=1.0, app_start_s=0.2, probe_period_s=0.2, warmup_s=1.0, slots=4,
        cores=1.0, drain_timeout_s=15.0, launch_timeout_s=4.0, cache_warm_requests=20, breaker_failures=3,
        breaker_window_s=30.0, breaker_backoff_s=10.0, breaker_backoff_max_s=60.0))
    controller: ControllerConfig = field(default_factory=lambda: ControllerConfig(
        interval_s=0.5, down_window_s=5.0, max_metric_age_s=3.0, max_up=(4, 1.0)))
    metric: str = "backlog"
    target: float = 2.0
    scrape_s: float = 0.5
    window_s: float = 1.0
    tick_s: float = 0.1
    queue_limit: int = 2000
    deadline_s: float = 10.0
    default_io_ms: int = 50
    default_hash_rounds: int = 200
    stalled_after_s: float = 5.0        # no successful pass of the control loop for this long: unhealthy
    max_running_loads: int = 2          # background bursts at a time (each has up to 256 threads)
    keep_loads: int = 20                # finished bursts shown in the state
    keep_events: int = 1000             # scale events remembered (the counters cover all of them)


class LiveService:
    """Fleet + pipeline + controller + a FIFO queue of real requests, all under one lock."""

    def __init__(self, config: LiveConfig | None = None, clock=None) -> None:
        """Build everything; call :meth:`start` to run the control loop."""
        self.cfg = copy.deepcopy(config or LiveConfig())
        self.clock = clock or SystemClock()
        self.cond = threading.Condition()
        self.registry = Registry()
        self._metrics()
        self.fleet = Fleet(self.clock, self.cfg.fleet, on_event=self._fleet_event,
                           busy_as_it_passes=True, keep_events=self.cfg.keep_events)
        self.pipeline = MetricsPipeline(self.clock, self.cfg.scrape_s, self.cfg.window_s)
        self.policy = TargetTrackingPolicy(self.cfg.metric, self.cfg.target)
        self.controller = Controller(self.clock, self.fleet, self.pipeline, self.policy, self.cfg.controller,
                                     on_decision=self._decision, keep=500)
        self.queue: deque = deque()
        self.window_lat: list[float] = []
        self.arrivals = 0
        self.config_generation = 0
        self.loads: dict[str, dict] = {}
        self._load_ids = itertools.count(1)
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self.peak_ready = self.fleet.ready_count
        self.last_pass = self.clock.now()       # end of the last successful pass of the control loop
        self._loop_error: str | None = None

    # -- metrics and logs ------------------------------------------------------
    def _metrics(self) -> None:
        r = self.registry
        self.m_requests = r.counter("work_requests_total", "Work requests by result (ok, shed, timed_out, lost).",
                                    ["result"])
        self.m_latency = r.histogram("work_latency_seconds", "Arrival to response for served work requests.",
                                     LATENCY_BUCKETS, window=50_000)
        self.m_wait = r.histogram("work_queue_wait_seconds", "Time a served request waited for a free slot.",
                                  LATENCY_BUCKETS, window=50_000)
        self.m_scale = r.counter("autoscaler_scale_events_total", "Changes of the desired size.", ["direction"])
        self.m_decisions = r.counter("autoscaler_decisions_total", "Control loop runs by action.", ["action"])
        self.m_instances = r.gauge("autoscaler_instances", "Instances by lifecycle state.", ["state"])

        def locked(read):
            """Read under the lock: the control loop may be launching instances while a scrape counts them."""
            def value():
                with self.cond:
                    return read()
            return value

        r.gauge("autoscaler_desired_instances", "The desired size.", fn=locked(lambda: self.fleet.desired))
        r.gauge("autoscaler_min_instances", "The configured minimum.", fn=locked(lambda: self.fleet.config.min_size))
        r.gauge("autoscaler_max_instances", "The configured maximum.", fn=locked(lambda: self.fleet.config.max_size))
        r.gauge("autoscaler_queue_depth", "Requests waiting for a slot.", fn=locked(lambda: len(self.queue)))
        r.gauge("autoscaler_in_flight", "Requests running on instances.", fn=locked(lambda: self.fleet.in_flight()))
        r.gauge("autoscaler_metric_age_seconds", "Age of the newest metrics sample the controller can see.",
                fn=locked(self._metric_age))
        r.gauge("autoscaler_launch_breaker_open", "1 while launches are paused by the breaker.",
                fn=locked(lambda: 1 if self.clock.now() < self.fleet.breaker_open_until else 0))
        r.counter("autoscaler_failed_launches_total", "Launches that never passed readiness.",
                  fn=locked(lambda: self.fleet.failed_launches))
        r.counter("autoscaler_killed_requests_total", "Requests killed by a scale-in.",
                  fn=locked(lambda: self.fleet.killed_requests))
        r.counter("autoscaler_instance_seconds_total", "Billed instance-seconds (the cost).",
                  fn=locked(lambda: self.fleet.instance_seconds))
        self.registry.before_expose(self._refresh)

    def _metric_age(self) -> float:
        agg = self.pipeline.read()
        return -1.0 if agg is None else round(agg.age_s, 3)

    def _refresh(self) -> None:
        with self.cond:
            self.fleet._account()
            for state, n in self.fleet.by_state().items():
                self.m_instances.set(n, state=state)

    def _fleet_event(self, kind: str, **fields) -> None:
        if kind == "scale":
            self.m_scale.inc(direction="up" if fields["new"] > fields["old"] else "down")
        log_event(LOGGER, f"fleet_{kind}", None, **fields)

    def _decision(self, d: Decision) -> None:
        self.m_decisions.inc(action=d.action)
        if d.action != "hold":
            log_event(LOGGER, "decision", f"ctl-{d.seq}", **d.view())

    # -- the control loop -------------------------------------------------------
    def tick(self) -> None:
        """One pass: lifecycle, scrape when due, decide when due; wakes waiting requests."""
        with self.cond:
            now = self.clock.now()
            self.fleet.tick()
            if self.pipeline.due(now):
                self.pipeline.scrape(self.fleet, len(self.queue), self.window_lat, self.arrivals)
                self.window_lat, self.arrivals = [], 0
            if self.controller.due(now):
                self.controller.step()
            self.peak_ready = max(self.peak_ready, self.fleet.ready_count)
            self.cond.notify_all()

    def _pass(self) -> None:
        """One pass that survives its own failure: a dead loop would freeze the fleet without a word."""
        try:
            self.tick()
        except Exception as err:  # noqa: BLE001 - whatever it is, the next pass must still run
            if repr(err) != self._loop_error:  # one line per kind of failure, not ten a second
                self._loop_error = repr(err)
                log_event(LOGGER, "loop_error", None, error=self._loop_error)
        else:
            self.last_pass, self._loop_error = self.clock.now(), None

    def stalled(self) -> bool:
        """True when the control loop has not finished a pass for ``stalled_after_s`` seconds."""
        return self.clock.now() - self.last_pass > self.cfg.stalled_after_s

    def start(self) -> "LiveService":
        def loop() -> None:
            while not self._stop.wait(self.cfg.tick_s):
                self._pass()

        self.last_pass = self.clock.now()
        self._thread = threading.Thread(target=loop, name="autoscaler-loop", daemon=True)
        self._thread.start()
        return self

    def stop(self) -> None:
        self._stop.set()
        if self._thread is not None:
            self._thread.join(timeout=2)

    # -- work -------------------------------------------------------------------
    def submit(self, io_ms: int | None = None, hash_rounds: int | None = None, request_id: str | None = None) -> dict:
        """Serve one request (blocks); raises :class:`Rejected` when it is shed, times out or is lost."""
        io_ms = self.cfg.default_io_ms if io_ms is None else io_ms
        hash_rounds = self.cfg.default_hash_rounds if hash_rounds is None else hash_rounds
        arrived = self.clock.now()
        ticket = object()  # compared by identity: two requests never match each other
        with self.cond:
            self.arrivals += 1
            if len(self.queue) >= self.cfg.queue_limit:
                self.m_requests.inc(result="shed")
                raise Rejected("shed", f"queue full ({self.cfg.queue_limit})")
            self.queue.append(ticket)
            while True:
                if self.queue[0] is ticket:
                    inst = self.fleet.pick()
                    if inst is not None:
                        self.queue.popleft()
                        break
                waited = self.clock.now() - arrived
                if waited >= self.cfg.deadline_s:
                    self.queue.remove(ticket)
                    self.m_requests.inc(result="timed_out")
                    self.cond.notify_all()
                    raise Rejected("timed_out", f"no free slot within {self.cfg.deadline_s:g} s")
                self.cond.wait(min(0.05, self.cfg.deadline_s - waited))
            miss = self.fleet.miss_share(inst)
            self.fleet.start(inst, 0.0, 0.0)  # the fleet counts the slot as busy from here; CPU is known at the end
            self.cond.notify_all()            # the next request in line may find a slot too
        started = self.clock.now()
        t0 = time.thread_time()
        h = (request_id or "work").encode()
        for _ in range(hash_rounds):
            h = hashlib.sha256(h).digest()
        cpu = time.thread_time() - t0
        if io_ms:
            time.sleep(io_ms * (1.0 + miss) / 1000.0)
        ended = self.clock.now()
        with self.cond:
            ok = self.fleet.finish(inst)
            self.fleet.record(cpu)
            if not ok:
                self.m_requests.inc(result="lost")
                self.cond.notify_all()
                raise Rejected("lost", f"instance {inst.id} was terminated while the request ran")
            latency = ended - arrived
            self.window_lat.append(latency)
            self.cond.notify_all()
        self.m_requests.inc(result="ok")
        self.m_latency.observe(latency)
        self.m_wait.observe(started - arrived)
        return {"instance": inst.id, "queued_ms": round((started - arrived) * 1000, 3),
                "service_ms": round((ended - started) * 1000, 3), "cold_cache_share": round(miss, 3),
                "digest": h.hex()[:16]}

    def start_load(self, requests: int, concurrency: int, io_ms: int | None = None,
                   hash_rounds: int | None = None) -> dict:
        """Send ``requests`` work items from ``concurrency`` threads in the background; returns its id.

        Raises :class:`TooManyLoads` while ``max_running_loads`` bursts are running: each one costs
        up to 256 threads. Only the last ``keep_loads`` finished ones are remembered.
        """
        counter = itertools.count()
        with self.cond:
            finished = [k for k, v in self.loads.items() if v["finished_at"] is not None]
            if len(self.loads) - len(finished) >= self.cfg.max_running_loads:
                raise TooManyLoads(f"{self.cfg.max_running_loads} loads are still running")
            for old in finished[:max(0, len(finished) + 1 - self.cfg.keep_loads)]:
                del self.loads[old]
            load_id = f"load-{next(self._load_ids):04d}"
            info = {"id": load_id, "requests": requests, "concurrency": concurrency, "done": 0, "ok": 0,
                    "rejected": {}, "started_at": round(self.clock.now(), 3), "finished_at": None}
            self.loads[load_id] = info

        def worker() -> None:
            while True:
                n = next(counter)
                if n >= requests:
                    return
                try:
                    self.submit(io_ms, hash_rounds, f"{load_id}-{n:06d}")
                    ok, reason = True, None
                except Rejected as err:
                    ok, reason = False, err.reason
                with self.cond:
                    info["done"] += 1
                    if ok:
                        info["ok"] += 1
                    else:
                        info["rejected"][reason] = info["rejected"].get(reason, 0) + 1
                    if info["done"] == requests:
                        info["finished_at"] = round(self.clock.now(), 3)

        for _ in range(concurrency):
            threading.Thread(target=worker, daemon=True).start()
        log_event(LOGGER, "load_started", load_id, requests=requests, concurrency=concurrency)
        return {k: info[k] for k in ("id", "requests", "concurrency", "started_at")}

    # -- configuration and faults ------------------------------------------------
    def config_view(self) -> dict:
        return {"generation": self.config_generation, "min": self.fleet.config.min_size,
                "max": self.fleet.config.max_size, "metric": self.policy.metric, "target": self.policy.target,
                "interval_s": self.controller.config.interval_s,
                "down_window_s": self.controller.config.down_window_s}

    def update_config(self, generation: int, min_size: int | None = None, max_size: int | None = None,
                      target: float | None = None) -> dict:
        """Compare-and-set on the config generation (409 in the API when it is stale)."""
        with self.cond:
            if generation != self.config_generation:
                raise ConfigConflict(f"config generation is {self.config_generation}, request named {generation}")
            if min_size is not None or max_size is not None:
                self.fleet.set_limits(min_size, max_size)
            if target is not None:
                self.policy = TargetTrackingPolicy(self.policy.metric, target)
                self.controller.policy = self.policy
            self.config_generation += 1
            log_event(LOGGER, "config_changed", None, **self.config_view())
            self.cond.notify_all()
            return self.config_view()

    def set_faults(self, metrics_outage: bool | None = None, bad_deploy: bool | None = None) -> dict:
        with self.cond:
            if metrics_outage is not None:
                self.pipeline.outage = metrics_outage
            if bad_deploy is not None:
                self.fleet.deploy("v2-bad" if bad_deploy else "v1", healthy=not bad_deploy)
            log_event(LOGGER, "faults", None, metrics_outage=self.pipeline.outage,
                      bad_deploy=not self.fleet.healthy_launches)
            return self.faults()

    def faults(self) -> dict:
        return {"metrics_outage": self.pipeline.outage, "bad_deploy": not self.fleet.healthy_launches,
                "version": self.fleet.version}

    # -- views --------------------------------------------------------------------
    def state(self) -> dict:
        with self.cond:
            snap = self.fleet.snapshot()
            last = self.controller.decisions[-1].view() if self.controller.decisions else None
            snap.update({"queue_depth": len(self.queue), "peak_ready": self.peak_ready, "config": self.config_view(),
                         "faults": self.faults(), "last_decision": last,
                         "loads": [dict(v, rejected=dict(v["rejected"])) for v in self.loads.values()]})
        snap["ready"] = snap["states"][READY]
        snap["settled"] = (snap["states"][BOOTING] == snap["states"][STARTING] == snap["states"][DRAINING] == 0
                           and snap["ready"] == snap["desired"])
        return snap

    def decisions(self, limit: int = 50) -> list[dict]:
        with self.cond:
            return [d.view() for d in list(self.controller.decisions)[-limit:]]
