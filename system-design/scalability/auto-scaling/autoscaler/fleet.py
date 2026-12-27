"""The fleet: worker instances with a real lifecycle, and the desired count the controller sets.

An instance is not capacity the moment it is asked for. It goes through

    BOOTING   the VM or container starts (``boot_s``); it costs money already
    STARTING  the process runs; readiness probes every ``probe_period_s``
              pass once the app has started (``app_start_s``)
    READY     receives work; for ``warmup_s`` its cache is cold, and with
              slow start it gets only part of its slots
    DRAINING  chosen for scale-in: takes no new work, finishes what it holds
              (up to ``drain_timeout_s``, then the rest is killed)
    TERMINATED / FAILED (a launch that never passed readiness)

The fleet keeps its size equal to ``desired`` (it reconciles, like an Auto
Scaling group or a Kubernetes ReplicaSet): it launches when it has too few
active instances and drains when it has too many. ``desired`` is written
with compare-and-set on a ``generation`` number, so two writers (the
reactive controller and a scheduled action, or two controller replicas
during a failover) cannot silently overwrite each other's decision.

Scale-in chooses its victims safely: instances that are not ready yet first
(they serve nothing), then the ready instance holding the least work, newest
first. It never goes below ``min_size`` and never above ``max_size``.

A **launch breaker** stops a bad deploy from burning money: when
``breaker_failures`` launches fail readiness within ``breaker_window_s``, the
fleet stops launching for ``breaker_backoff_s`` (doubling each time it trips)
and keeps the healthy instances it has. Launches that fail while it is
already open do not trip it again: a batch that was launched together is one
piece of bad news, not several. The breaker belongs to the launch template
version: deploying a new version (the fix, or the rollback) closes it at
once. It also cancels what is still starting from an old version that has no
ready instance, so broken instances do not hold the places of healthy ones,
and later failures of an old version do not count against the new one.

The fleet also keeps the accounting the metrics pipeline needs: CPU seconds,
busy slot-seconds and ready-seconds since the last scrape, and the
instance-seconds that the bill is made of (every instance that is not
terminated is billed, booting ones included). The simulation knows how long
a request will take and credits its busy time when it starts; the live
service does not, so there busy time is credited as it passes
(``busy_as_it_passes``).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from collections import deque
from dataclasses import dataclass, field

BOOTING, STARTING, READY, DRAINING, TERMINATED, FAILED = (
    "booting", "starting", "ready", "draining", "terminated", "failed")
ACTIVE = (BOOTING, STARTING, READY)  # count toward ``desired``
BILLED = (BOOTING, STARTING, READY, DRAINING)


class Conflict(Exception):
    """``set_desired`` was called with a generation that is no longer current."""


@dataclass
class FleetConfig:
    """Sizes and delays of one fleet (defaults: a small VM-like worker)."""

    min_size: int = 2
    max_size: int = 30
    initial: int | None = None          # instances at start (default min_size), already ready and warm
    boot_s: float = 60.0                # launch until the process runs
    app_start_s: float = 10.0           # process start until readiness can pass
    probe_period_s: float = 10.0        # readiness probe period
    warmup_s: float = 60.0              # cold cache and slow start after ready
    slots: int = 2                      # concurrent requests per instance
    cores: float = 2.0                  # for CPU utilisation
    slow_start: bool = True             # ramp a new instance's slots over warmup_s
    slow_start_floor: float = 0.25      # share of slots at the start of the ramp
    drain: bool = True                  # scale-in drains (False: kill at once)
    drain_timeout_s: float = 30.0       # then whatever is still running is killed
    launch_timeout_s: float = 300.0     # not ready by then: failed and terminated (health check grace)
    cache_warm_requests: int = 200      # requests served until the local cache is warm
    breaker: bool = True                # launch circuit breaker on/off
    breaker_failures: int = 3
    breaker_window_s: float = 900.0
    breaker_backoff_s: float = 300.0
    breaker_backoff_max_s: float = 3600.0

    def __post_init__(self) -> None:
        if not 0 <= self.min_size <= self.max_size:
            raise ValueError("need 0 <= min_size <= max_size")
        if self.slots < 1 or self.cores <= 0:
            raise ValueError("slots and cores must be positive")

    @property
    def time_to_ready_s(self) -> float:
        """Launch to the first passing readiness probe."""
        return self.boot_s + math.ceil(self.app_start_s / self.probe_period_s) * self.probe_period_s


class Instance:
    """One worker. Plain attributes (``__slots__``) because the simulation touches them millions of times."""

    __slots__ = ("id", "state", "launched_at", "ready_at", "drain_started", "ended_at", "busy", "served",
                 "healthy", "killed", "cap", "version")

    def __init__(self, iid: str, now: float, healthy: bool = True, version: str = "v1") -> None:
        self.id = iid
        self.version = version  # the launch template it started from
        self.state = BOOTING
        self.launched_at = now
        self.ready_at: float | None = None
        self.drain_started: float | None = None
        self.ended_at: float | None = None
        self.busy = 0          # requests running on it now
        self.served = 0        # requests it finished (warms its cache)
        self.healthy = healthy  # False: the bad deploy, readiness never passes
        self.killed = 0        # requests killed when it was terminated with work in flight
        self.cap = 0           # effective slots now (slow start); 0 unless ready

    def view(self, now: float) -> dict:
        """A JSON-friendly snapshot."""
        return {"id": self.id, "state": self.state, "busy": self.busy, "served": self.served,
                "age_s": round(now - self.launched_at, 3), "slots": self.cap, "healthy": self.healthy}


@dataclass
class ScaleEvent:
    """One change of ``desired``."""

    t: float
    old: int
    new: int
    actor: str
    reason: str = ""

    @property
    def direction(self) -> str:
        return "up" if self.new > self.old else "down"

    def view(self) -> dict:
        return {"t": round(self.t, 3), "from": self.old, "to": self.new, "actor": self.actor, "reason": self.reason}


@dataclass
class Window:
    """Accounting since the last scrape (the metrics pipeline takes and resets it)."""

    cpu_s: float = 0.0       # CPU seconds of requests started on ready instances
    busy_s: float = 0.0      # slot-seconds of requests (credited at their start, or as they pass)
    ready_s: float = 0.0     # instance-seconds in READY
    started: int = 0


class Fleet:
    """Instances, ``desired`` with a generation, reconciliation, draining and cost accounting."""

    def __init__(self, clock, config: FleetConfig | None = None, on_event=None, busy_as_it_passes: bool = False,
                 keep_events: int | None = None) -> None:
        """Start with ``config.initial`` (default ``min_size``) ready, warm instances.

        ``busy_as_it_passes`` integrates the busy slots of ready instances over
        time, for a caller that does not know service times in advance;
        ``keep_events`` bounds ``events`` for a process that runs for months.
        """
        self.clock = clock
        self.config = config or FleetConfig()
        self.on_event = on_event  # optional callback(kind, **fields) for logs and metrics
        self.instances: dict[str, Instance] = {}
        self._seq = 0
        self.generation = 0
        self.version = "v1"                # the launch template new instances start from
        self.healthy_launches = True      # False after a bad deploy: new instances fail readiness
        self.busy_as_it_passes = busy_as_it_passes
        self.events: deque[ScaleEvent] = deque(maxlen=keep_events)
        self.scale_counts = {"up": 0, "down": 0}
        self.window = Window()
        self.instance_seconds = 0.0
        self.failed_launches = 0
        self.killed_requests = 0
        self.never_ready_seconds = 0.0    # billed seconds of instances that ended without ever being ready
        self.launches = 0
        self._failures: list[float] = []
        self.breaker_open_until = -math.inf
        self._breaker_trips = 0
        self._last_account = clock.now()
        self.ready: list[Instance] = []   # READY instances, in launch order (dispatch looks only here)
        n = self.config.min_size if self.config.initial is None else self.config.initial
        if not self.config.min_size <= n <= self.config.max_size:
            raise ValueError("initial size must be within [min_size, max_size]")
        now = clock.now()
        for _ in range(n):
            inst = self._new_instance(now, healthy=True)
            inst.state, inst.ready_at, inst.served = READY, now - self.config.warmup_s, self.config.cache_warm_requests
            inst.launched_at = now - self.config.time_to_ready_s - self.config.warmup_s
            inst.cap = self.config.slots
        self.desired = n
        self._refresh_ready()

    # -- views --------------------------------------------------------------
    def count(self, *states: str) -> int:
        return sum(1 for i in self.instances.values() if i.state in states)

    @property
    def active(self) -> int:
        """Instances that count toward ``desired`` (booting, starting, ready)."""
        return self.count(*ACTIVE)

    @property
    def ready_count(self) -> int:
        return len(self.ready)

    def in_flight(self) -> int:
        return sum(i.busy for i in self.instances.values() if i.state in (READY, DRAINING))

    def by_state(self) -> dict[str, int]:
        out = {s: 0 for s in (BOOTING, STARTING, READY, DRAINING)}
        for i in self.instances.values():
            if i.state in out:
                out[i.state] += 1
        return out

    def snapshot(self) -> dict:
        now = self.clock.now()
        live = [i.view(now) for i in self.instances.values() if i.state in BILLED]
        return {"desired": self.desired, "generation": self.generation, "min": self.config.min_size,
                "max": self.config.max_size, "states": self.by_state(), "instances": live,
                "in_flight": self.in_flight(), "instance_seconds": round(self.instance_seconds, 3),
                "failed_launches": self.failed_launches, "killed_requests": self.killed_requests,
                "never_ready_seconds": round(self.never_ready_seconds, 3),
                "breaker_open": now < self.breaker_open_until,
                "scale_events": dict(self.scale_counts)}

    # -- desired ------------------------------------------------------------
    def set_desired(self, n: int, expected_generation: int | None = None, actor: str = "controller",
                    reason: str = "") -> int:
        """Set the desired size (clamped to [min, max]) and reconcile; returns the value set.

        ``expected_generation`` makes it a compare-and-set: if anyone wrote
        ``desired`` since the caller read it, :class:`Conflict` is raised and
        nothing changes. ``None`` is a blind write (last writer wins).
        """
        if expected_generation is not None and expected_generation != self.generation:
            raise Conflict(f"generation is {self.generation}, caller read {expected_generation}")
        n = max(self.config.min_size, min(self.config.max_size, int(n)))
        if n != self.desired:
            self._account()
            event = ScaleEvent(self.clock.now(), self.desired, n, actor, reason)
            self.events.append(event)
            self.scale_counts[event.direction] += 1
            self._emit("scale", old=self.desired, new=n, actor=actor, reason=reason)
            self.desired = n
            self.generation += 1
        self.reconcile()
        return n

    def set_limits(self, min_size: int | None = None, max_size: int | None = None) -> None:
        """Change min and/or max (a scheduled action or an operator); ``desired`` is clamped into them."""
        lo = self.config.min_size if min_size is None else min_size
        hi = self.config.max_size if max_size is None else max_size
        if not 0 <= lo <= hi:
            raise ValueError("need 0 <= min <= max")
        self.config.min_size, self.config.max_size = lo, hi
        self.generation += 1
        clamped = max(lo, min(hi, self.desired))
        if clamped != self.desired:
            self.set_desired(clamped, actor="limits", reason=f"min {lo}, max {hi}")
        self.reconcile()

    def deploy(self, version: str, healthy: bool = True) -> None:
        """Point new launches at ``version`` (``healthy=False``: it never passes readiness).

        The launch breaker belongs to a version: a new version (a fix or a
        rollback) closes it, so recovery is not delayed by the old backoff.
        Instances still starting from a version that has no ready instance are
        cancelled and launched again from the new one: after a bad deploy they
        would count as capacity on the way until their launch timeout. Starts
        of a version that serves already are left alone, and ready instances
        are not replaced here (that is a rolling update).
        """
        if version != self.version:
            self.version, self._failures, self._breaker_trips = version, [], 0
            self.breaker_open_until = -math.inf
            self._emit("deploy", version=version, healthy=healthy)
            self._account()
            works = {i.version for i in self.ready} | {version}
            for inst in self.instances.values():
                if inst.state in (BOOTING, STARTING) and inst.version not in works:
                    self._terminate(inst, self.clock.now(), TERMINATED)
        self.healthy_launches = healthy
        self.reconcile()

    # -- lifecycle ----------------------------------------------------------
    def _new_instance(self, now: float, healthy: bool) -> Instance:
        self._seq += 1
        inst = Instance(f"i-{self._seq:04d}", now, healthy, self.version)
        self.instances[inst.id] = inst
        self.launches += 1
        return inst

    def _emit(self, kind: str, **fields) -> None:
        if self.on_event is not None:
            self.on_event(kind, **fields)

    def reconcile(self) -> None:
        """Launch or drain until the active count equals ``desired``."""
        now = self.clock.now()
        active = [i for i in self.instances.values() if i.state in ACTIVE]
        missing = self.desired - len(active)
        if missing > 0:
            if now < self.breaker_open_until:
                return
            self._account()
            for _ in range(missing):
                inst = self._new_instance(now, self.healthy_launches)
                self._emit("launch", instance=inst.id, healthy=inst.healthy)
        elif missing < 0:
            self._account()
            for inst in self._victims(active, -missing):
                if inst.state != READY:
                    self._terminate(inst, now, TERMINATED)  # serves nothing yet: just cancel it
                elif self.config.drain:
                    inst.state, inst.drain_started, inst.cap = DRAINING, now, 0
                    self._emit("drain", instance=inst.id, busy=inst.busy)
                    if inst.busy == 0:
                        self._terminate(inst, now, TERMINATED)
                else:
                    self._terminate(inst, now, TERMINATED)
            self._refresh_ready()

    @staticmethod
    def _victims(active: list[Instance], k: int) -> list[Instance]:
        """Not-ready first (newest first), then ready with the least work (newest first)."""
        def order(i: Instance):
            return (i.state == READY, i.busy, -i.launched_at, i.id)
        return sorted(active, key=order)[:k]

    def _terminate(self, inst: Instance, now: float, state: str) -> None:
        if inst.busy:
            inst.killed = inst.busy  # their finish() calls will report them lost
            self.killed_requests += inst.busy
            self._emit("killed", instance=inst.id, requests=inst.busy)
        if inst.ready_at is None:
            self.never_ready_seconds += now - inst.launched_at
        inst.state, inst.ended_at, inst.cap, inst.busy = state, now, 0, 0

    def tick(self) -> bool:
        """Advance every instance's lifecycle to now; returns True if dispatch capacity changed."""
        now = self.clock.now()
        self._account()
        cfg = self.config
        changed = False
        for inst in list(self.instances.values()):
            st = inst.state
            if st == BOOTING and now >= inst.launched_at + cfg.boot_s:
                inst.state = st = STARTING
            if st == STARTING:
                if inst.healthy and now >= inst.launched_at + cfg.time_to_ready_s:
                    inst.state, inst.ready_at = READY, inst.launched_at + cfg.time_to_ready_s
                    changed = True
                    self._emit("ready", instance=inst.id)
                elif now >= inst.launched_at + cfg.launch_timeout_s:
                    self._terminate(inst, now, FAILED)
                    self._launch_failed(now, inst)
            elif st == DRAINING and (inst.busy == 0 or now >= inst.drain_started + cfg.drain_timeout_s):
                self._terminate(inst, now, TERMINATED)
            if inst.state == READY:
                cap = self._capacity(inst, now)
                if cap != inst.cap:
                    inst.cap, changed = cap, True
        if changed:
            self._refresh_ready()
        # replace failed or cancelled instances so the active count meets desired
        if self.active < self.desired:
            before = self.launches
            self.reconcile()
            changed = changed or self.launches != before
        # forget long-gone instances so the dict stays small
        if len(self.instances) > 4 * max(1, self.config.max_size):
            for iid in [k for k, i in self.instances.items() if i.state in (TERMINATED, FAILED)
                        and i.busy == 0 and i.killed == 0]:
                del self.instances[iid]
        return changed

    def _launch_failed(self, now: float, inst: Instance) -> None:
        cfg = self.config
        self.failed_launches += 1
        self._emit("launch_failed", instance=inst.id)
        if not cfg.breaker or inst.version != self.version:
            return  # the breaker is about the version that is launched now
        if now < self.breaker_open_until:
            return  # already open: the rest of the same batch must not double the pause
        self._failures = [t for t in self._failures if t > now - cfg.breaker_window_s] + [now]
        if len(self._failures) >= cfg.breaker_failures:
            backoff = min(cfg.breaker_backoff_max_s, cfg.breaker_backoff_s * 2 ** self._breaker_trips)
            self._breaker_trips += 1
            self.breaker_open_until = now + backoff
            self._failures.clear()
            self._emit("breaker_open", until=round(self.breaker_open_until, 3), backoff_s=backoff)

    def _capacity(self, inst: Instance, now: float) -> int:
        cfg = self.config
        if not cfg.slow_start or cfg.warmup_s <= 0:
            return cfg.slots
        share = max(cfg.slow_start_floor, (now - inst.ready_at) / cfg.warmup_s)
        return cfg.slots if share >= 1 else max(1, int(cfg.slots * share))

    def _refresh_ready(self) -> None:
        self.ready = [i for i in self.instances.values() if i.state == READY]

    def _account(self) -> None:
        """Integrate billed instance-seconds and ready-seconds up to now."""
        now = self.clock.now()
        dt = now - self._last_account
        if dt > 0:
            billed = ready = busy = 0
            for i in self.instances.values():
                if i.state in BILLED:
                    billed += 1
                    if i.state == READY:  # work on a draining instance needs no capacity from the others
                        ready += 1
                        busy += i.busy
            self.instance_seconds += billed * dt
            self.window.ready_s += ready * dt
            if self.busy_as_it_passes:
                self.window.busy_s += busy * dt
            self._last_account = now

    # -- work ---------------------------------------------------------------
    def pick(self) -> Instance | None:
        """The ready instance with the most free share of its slots (least outstanding), or None."""
        best, best_load = None, 2.0
        for inst in self.ready:
            if inst.busy < inst.cap:
                load = inst.busy / inst.cap
                if load < best_load:
                    best, best_load = inst, load
        return best

    def miss_share(self, inst: Instance) -> float:
        """Share of a request's reads that miss the instance's local cache (1 when cold, 0 when warm)."""
        w = self.config.cache_warm_requests
        return 0.0 if w <= 0 or inst.served >= w else 1.0 - inst.served / w

    def start(self, inst: Instance, cpu_s: float, service_s: float) -> None:
        """A request starts on ``inst``; its busy time is ``service_s``, or is credited as it passes."""
        if self.busy_as_it_passes:
            self._account()  # up to now without this request
            service_s = 0.0
        inst.busy += 1
        w = self.window
        w.cpu_s += cpu_s
        w.busy_s += service_s
        w.started += 1

    def finish(self, inst: Instance) -> bool:
        """A request on ``inst`` ends; False if the instance was killed under it (the request is lost)."""
        if inst.killed:
            inst.killed -= 1
            return False
        if self.busy_as_it_passes:
            self._account()  # up to now with this request
        inst.busy -= 1
        inst.served += 1
        if inst.state == DRAINING and inst.busy == 0:
            self._account()
            self._terminate(inst, self.clock.now(), TERMINATED)
        return True

    def record(self, cpu_s: float) -> None:
        """Add measured CPU time (the live service knows it only when a request ends)."""
        self.window.cpu_s += cpu_s

    def take_window(self) -> Window:
        """Return the accounting since the last call and start a new window."""
        self._account()
        w, self.window = self.window, Window()
        return w
