"""What ``make run`` serves: a small cache fleet, and the checker that watches it.

The two halves only meet through :class:`~cachecheck.model.SystemClient`. In
``make run`` the checker talks to the fleet over HTTP, like a separate
service. In the tests it can also call the fleet directly, on a fake clock.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import logging
import threading
from collections.abc import Iterator
from typing import Any

from cachecheck.checker import CheckerConfig, ConsistencyChecker
from cachecheck.metrics import Family, Histogram, log_event
from cachecheck.model import SystemClient
from cachecheck.system import BUGS, Fleet

LOGGER = logging.getLogger("cachecheck.service")

#: ``make run`` turns the 1, 5 and 10 minutes into 1, 5 and 10 seconds, so that a person can watch.
DEMO_CONFIG = CheckerConfig(report_ages_ms=(1_000, 5_000, 10_000), first_look_ms=400, recheck_ms=500, grace=0.5,
                            max_delay_ms=3_000, alert_age_ms=1_000, window_ms=60_000, breaker_ms=500)


def demo_fleet(clock: Any) -> Fleet:
    """Three replicas with short lags, and every delete lost once ``lost_delete`` is planted."""
    return Fleet(clock, lag_ms=50, fill_ms=(5, 50), slow_fill_ms=(200, 300), lost_one_in=1)


class Service:
    """The fleet, the checker and the background loop that drives both."""

    def __init__(self, fleet: Fleet, clock: Any, config: CheckerConfig = DEMO_CONFIG) -> None:
        """The checker calls the fleet directly until :meth:`watch` gives it another client."""
        self.fleet = fleet
        self.clock = clock
        self.config = config
        self.watch(fleet)
        self.latency = Histogram("http_request_duration_seconds", "server time per request")
        self.requests: dict[tuple[str, str, int], int] = {}
        self._lock = threading.Lock()
        self._heartbeat_ms = float("-inf")
        self._last_state = ""
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None

    def watch(self, client: SystemClient) -> None:
        """Start a new checker that reaches the system through ``client``."""
        self.checker = ConsistencyChecker(client, self.clock, self.config)

    def step(self) -> None:
        """One turn of the loop: a heartbeat every second, one tick, one log line when the state changes."""
        now = self.clock.now_ms()
        if now - self._heartbeat_ms >= 1_000:
            self._heartbeat_ms = now
            self.fleet.heartbeat()
        self.checker.tick()
        report = self.checker.report()
        if report["state"] != self._last_state:
            log_event(LOGGER, "state_changed", old=self._last_state, new=report["state"], doubts=report["doubts"],
                      delay_ms=report["delay_ms"])
            self._last_state = report["state"]

    def start(self, every_s: float = 0.1) -> None:
        """Run :meth:`step` on a background thread. A turn that fails is logged, and the next one runs."""
        def loop() -> None:
            while not self._stop.wait(every_s):
                try:
                    self.step()
                except Exception as error:  # a dead loop would end the server; a failing one shows as delay
                    log_event(LOGGER, "loop_error", level=logging.ERROR, error=repr(error))

        self._thread = threading.Thread(target=loop, daemon=True)
        self._thread.start()

    def stop(self) -> None:
        """Stop the background thread and wait for it."""
        self._stop.set()
        self.wait()

    def wait(self) -> None:
        """Block until the background thread ends."""
        if self._thread is not None:
            self._thread.join()

    def set_fault(self, name: str, on: bool) -> bool:
        """Plant or fix a bug, or ``stream_lost``, ``database_down``, ``replica_down:<name>``. False if unknown."""
        kind, _, replica = name.partition(":")
        if name in BUGS:
            (self.fleet.plant if on else self.fleet.fix)(name)
        elif name == "stream_lost":
            self.fleet.stream.connected = not on
        elif name == "database_down":
            self.fleet.database_up = not on
        elif kind == "replica_down" and replica in self.fleet.replicas():
            self.fleet.set_reachable(replica, not on)
        else:
            return False
        return True

    def count_request(self, method: str, route: str, status: int, seconds: float) -> None:
        """Count one HTTP request."""
        with self._lock:
            slot = (method, route, status)
            self.requests[slot] = self.requests.get(slot, 0) + 1
        self.latency.observe(seconds)

    def families(self) -> Iterator[Family | Histogram]:
        """Everything ``GET /metrics`` shows, read at scrape time."""
        checker, tracer = self.checker, self.fleet.tracer
        report = checker.report()
        with self._lock:
            requests = sorted(self.requests.items())
        yield Family("cachecheck_state", "gauge", "1 for the state the checker is in",
                     [({"state": s}, float(s == report["state"])) for s in ("ok", "inconsistent", "unknown")])
        yield Family("cachecheck_delay_ms", "gauge", "how far the checker is behind",
                     [({"part": part}, report[f"{part}_delay_ms"]) for part in ("stream", "queue")])
        yield Family("cachecheck_pending_samples", "gauge", "samples waiting for a look", [({}, report["pending"])])
        yield Family("cachecheck_nines", "gauge", "nines of right samples over the window; absent when unknown",
                     [({"age_ms": f"{a['age_ms']:g}", "bound": a["bound"]}, a["nines"]) for a in report["ages"]
                      if a["nines"] is not None])
        yield Family("cachecheck_samples_total", "counter", "samples decided, by age, replica and result",
                     [({"age_ms": f"{age:g}", "replica": replica, "result": result}, n)
                      for (age, replica, result), n in sorted(checker.totals.items())])
        yield Family("cachecheck_work_total", "counter", "what the checker did and what it cost",
                     [({"kind": kind}, n) for kind, n in sorted(checker.stats.items())])
        yield Family("cachecheck_trace_records_total", "counter", "trace records offered and kept",
                     [({"kind": "offered"}, tracer.offered), ({"kind": "kept"}, tracer.kept)])
        yield Family("http_requests_total", "counter", "requests by method, route template and status",
                     [({"method": m, "route": r, "status": str(s)}, n) for (m, r, s), n in requests])
        yield self.latency
