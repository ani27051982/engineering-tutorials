"""The metrics pipeline between the fleet and the controller: scrape, window, lag, outages.

The controller never sees the fleet directly. It sees what a metrics system
collected: one sample every ``scrape_s`` seconds (CPU, requests in flight,
queue depth, latency, arrival rate), averaged over ``window_s`` seconds and
visible only after ``lag_s`` seconds of ingestion delay. That is the first
source of reaction delay in any autoscaler (Kubernetes' metrics-server and
CloudWatch both aggregate over windows), and the reason the controller must
check how **old** its input is: during a pipeline outage no new samples
arrive, and an autoscaler that reads "no data" as "zero load" scales the
fleet down to its minimum at the worst possible moment.

The signals, per ready instance:

* ``cpu``: CPU seconds used / (ready seconds x cores), 0 to 1. It lies for
  IO-bound work: a worker waiting on a database is busy but its CPU is idle.
* ``in_flight``: requests being served (busy slot-seconds / ready seconds).
* ``backlog``: in flight plus queued requests per ready instance (the queue
  is sampled at the scrape). The "backlog per instance" that queue-driven
  scaling (KEDA, AWS) targets; unlike CPU it keeps growing past saturation.
* ``p95_s``: latency p95 of the requests completed in the scrape interval.
* ``rps``: arrivals per second per ready instance (demand, not work done:
  it does not saturate and is not inflated by a queue that is draining).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from dataclasses import dataclass


@dataclass(frozen=True)
class Sample:
    """One scrape."""

    t: float
    ready: int
    cpu: float
    in_flight: float
    queue: int
    backlog: float
    p95_s: float | None
    rps: float
    totals: tuple[float, float, float, float] = (0.0, 0.0, 0.0, 0.0)  # cpu, in_flight, backlog, rps of the fleet


TOTALS = ("cpu", "in_flight", "backlog", "rps")


@dataclass(frozen=True)
class Aggregate:
    """What the controller reads: the mean of the samples in the window, and how old they are."""

    t: float              # time of the newest sample used
    age_s: float          # now - t
    samples: int
    ready: int            # ready instances at the newest sample
    cpu: float
    in_flight: float
    queue: float
    backlog: float
    p95_s: float | None
    rps: float
    totals: tuple[float, float, float, float] = (0.0, 0.0, 0.0, 0.0)

    def value(self, metric: str) -> float:
        """The named signal (``cpu``, ``in_flight``, ``backlog``, ``latency`` (p95) or ``rps``)."""
        if metric == "latency":
            return 0.0 if self.p95_s is None else self.p95_s
        return float(getattr(self, metric))

    def total(self, metric: str) -> float:
        """The fleet-wide amount of a proportional signal (busy instances for ``cpu``, requests otherwise).

        Each sample's total is its per-instance value times the *average*
        number of ready instances during that scrape interval, and the
        window's total is their mean, so a fleet that grew inside the window
        is not counted at its new size for the whole window.
        """
        return self.totals[TOTALS.index(metric)]

    @staticmethod
    def zero(now: float, ready: int) -> "Aggregate":
        """What a naive controller pretends it read when there is no data (see the bug regression)."""
        return Aggregate(now, 0.0, 0, ready, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)


def percentile(sorted_values: list[float], q: float) -> float:
    """Nearest-rank percentile of an already sorted list (0.0 when empty)."""
    if not sorted_values:
        return 0.0
    return sorted_values[max(1, math.ceil(q * len(sorted_values))) - 1]


class MetricsPipeline:
    """Collects samples on a fixed period; serves windowed, lagged aggregates; can be broken."""

    def __init__(self, clock, scrape_s: float = 15.0, window_s: float = 60.0, lag_s: float = 0.0) -> None:
        """Scrape every ``scrape_s``; aggregate over ``window_s``; make samples visible after ``lag_s``."""
        if scrape_s <= 0 or window_s < scrape_s:
            raise ValueError("need 0 < scrape_s <= window_s")
        self.clock = clock
        self.scrape_s, self.window_s, self.lag_s = scrape_s, window_s, lag_s
        self.samples: list[Sample] = []
        self.next_scrape = clock.now() + scrape_s
        self.outage = False         # True: scrapes are lost (the pipeline is down)
        self.dropped = 0
        self._last_scrape = clock.now()

    def due(self, now: float) -> bool:
        return now >= self.next_scrape - 1e-9

    def scrape(self, fleet, queue_len: int, latencies: list[float], arrivals: int) -> Sample | None:
        """Take one sample from the fleet's window accounting; None if the pipeline is down."""
        now = self.clock.now()
        elapsed = max(1e-9, now - self._last_scrape)
        self._last_scrape = now
        self.next_scrape = now + self.scrape_s
        w = fleet.take_window()
        if self.outage:
            self.dropped += 1
            return None
        ready = fleet.ready_count
        cores = fleet.config.cores
        cpu = w.cpu_s / (w.ready_s * cores) if w.ready_s > 0 else 0.0
        in_flight = w.busy_s / w.ready_s if w.ready_s > 0 else 0.0
        backlog = in_flight + queue_len / max(1, ready)
        p95 = percentile(sorted(latencies), 0.95) if latencies else None
        avg_ready = w.ready_s / elapsed                       # mean ready instances during the interval
        totals = (min(cpu, 1.0) * avg_ready, w.busy_s / elapsed, w.busy_s / elapsed + queue_len, arrivals / elapsed)
        s = Sample(now, ready, min(cpu, 1.0), in_flight, queue_len, backlog, p95, arrivals / elapsed / max(1, ready),
                   totals)
        self.samples.append(s)
        horizon = now - self.lag_s - self.window_s - 4 * self.scrape_s
        if len(self.samples) > 64 and self.samples[0].t < horizon:
            self.samples = [x for x in self.samples if x.t >= horizon]
        return s

    def read(self, now: float | None = None) -> Aggregate | None:
        """The window ending at the newest visible sample; None if nothing was ever visible."""
        now = self.clock.now() if now is None else now
        visible_until = now - self.lag_s
        vis = [s for s in self.samples if s.t <= visible_until + 1e-9]
        if not vis:
            return None
        newest = vis[-1]
        win = [s for s in vis if s.t > newest.t - self.window_s + 1e-9]
        n = len(win)
        p95s = [s.p95_s for s in win if s.p95_s is not None]
        return Aggregate(
            t=newest.t, age_s=now - newest.t, samples=n, ready=newest.ready,
            cpu=sum(s.cpu for s in win) / n, in_flight=sum(s.in_flight for s in win) / n,
            queue=sum(s.queue for s in win) / n, backlog=sum(s.backlog for s in win) / n,
            p95_s=(sum(p95s) / len(p95s)) if p95s else None, rps=sum(s.rps for s in win) / n,
            totals=tuple(sum(s.totals[k] for s in win) / n for k in range(4)))
