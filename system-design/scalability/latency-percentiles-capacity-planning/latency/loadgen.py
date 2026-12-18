"""Load generators on a virtual clock: coordinated omission, and open against closed load.

**Coordinated omission** (Gil Tene's name for it). A load generator with a
fixed number of connections sends the next request on a connection only
when the previous answer arrived. If the server stalls for 2 s, the
generator stalls with it: the one request in flight is measured at 2 s,
and the 199 requests that real users would have sent during the stall are
never sent, so they are never measured. The slow period is "coordinated"
away, and p99 looks like a normal day. Two fixes:

* measure each request from its **intended** start time (when the schedule
  said it should go out), not from when the busy connection could finally
  send it; this is what wrk2 and other constant-rate tools do;
* or, after the fact, add the missing samples with
  :meth:`LogLinearHistogram.record_corrected` (HdrHistogram's correction
  with an expected interval).

**Open against closed load.** In an *open* model requests arrive at a rate
that does not depend on how fast they are answered (users on the internet
do not wait for each other). In a *closed* model a fixed population of
``N`` users each sends, waits for the answer, thinks for ``Z`` and sends
again, so the arrival rate drops when the server slows down: by Little's
law ``X = N / (R + Z)``. A closed test can never push a server past 100%,
so it never shows the queue that an open overload builds.

The server model is ``c`` FIFO workers with service time ``base + Exp(extra)``
and optional *stalls* (a GC pause, a VM migration, a lock): during a stall
no worker makes progress, and work in service is delayed by the stall.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import math
import random
from dataclasses import dataclass, field


@dataclass
class ServerModel:
    """``workers`` FIFO workers; service time ``base_ms + Exp(mean extra_ms)``; stalls freeze everything."""

    workers: int = 1
    base_ms: float = 1.0
    extra_ms: float = 0.8
    stalls: list[tuple[float, float]] = field(default_factory=list)  # (start_ms, duration_ms)

    def finish_time(self, start: float, work: float) -> float:
        """When ``work`` ms of service that may start at ``start`` completes, given the stalls."""
        t = start
        for a, d in sorted(self.stalls):
            b = a + d
            if a <= t < b:
                t = b
        finish = t + work
        for a, d in sorted(self.stalls):
            if t < a < finish:
                finish += d
        return finish


@dataclass
class Request:
    """One request as the generator saw it (times in ms of virtual time)."""

    conn: int
    intended_ms: float
    sent_ms: float
    done_ms: float

    @property
    def measured_ms(self) -> float:
        """Latency from when it was actually sent (what a naive closed-loop tool reports)."""
        return self.done_ms - self.sent_ms

    @property
    def corrected_ms(self) -> float:
        """Latency from when it should have been sent (what a user would have seen)."""
        return self.done_ms - self.intended_ms


def run_closed_schedule(server: ServerModel, connections: int, rate_per_conn: float, duration_ms: float,
                        seed: int, catch_up: bool = True) -> list[Request]:
    """A closed-loop generator that *aims* for a fixed rate per connection.

    Connection ``k`` wants to send a request every ``1 / rate`` (staggered
    per connection) but can only send once the previous answer is back.

    * ``catch_up=True`` keeps the original schedule (wrk2 style): request
      ``i`` is *intended* at ``i / rate`` and sent at ``max(intended,
      previous done)``, so after a stall the late requests go out back to
      back. Measuring from ``intended_ms`` is then the honest latency.
    * ``catch_up=False`` re-anchors (a naive "send, wait, sleep" loop): the
      next request is due one interval after the previous one *was due or
      finished*, whichever is later. Requests that the stall swallowed
      simply never exist, so there is nothing to correct from; only
      :meth:`~latency.histogram.LogLinearHistogram.record_corrected` can add them back.

    Stops scheduling at ``duration_ms``.
    """
    rng = random.Random(seed)
    interval = 1000 / rate_per_conn
    free = [0.0] * server.workers
    heap: list[tuple[float, int, int, float]] = []  # (send time, conn, i, intended)
    for k in range(connections):
        offset = interval * k / connections
        heapq.heappush(heap, (offset, k, 0, offset))
    out: list[Request] = []
    while heap:
        sent, k, i, intended = heapq.heappop(heap)
        start = max(sent, heapq.heappop(free))
        done = server.finish_time(start, server.base_ms + rng.expovariate(1 / server.extra_ms))
        heapq.heappush(free, done)
        out.append(Request(k, intended, sent, done))
        nxt = intended + interval if catch_up else max(intended + interval, done)
        if nxt < duration_ms:
            heapq.heappush(heap, (max(nxt, done), k, i + 1, nxt))
    return out


def run_open(server: ServerModel, rate_per_s: float, duration_ms: float, seed: int,
             poisson: bool = True) -> list[Request]:
    """Open load: arrivals at ``rate_per_s`` (Poisson or evenly spaced) whatever the server does."""
    rng = random.Random(seed)
    free = [0.0] * server.workers
    out: list[Request] = []
    t = 0.0
    gap = 1000 / rate_per_s
    while True:
        t += rng.expovariate(1 / gap) if poisson else gap
        if t >= duration_ms:
            break
        start = max(t, heapq.heappop(free))
        done = server.finish_time(start, server.base_ms + rng.expovariate(1 / server.extra_ms))
        heapq.heappush(free, done)
        out.append(Request(0, t, t, done))
    return out


def run_closed_users(server: ServerModel, users: int, think_ms: float, duration_ms: float,
                     seed: int) -> list[Request]:
    """Closed load: ``users`` each send, wait for the answer, think ``Exp(think_ms)``, send again."""
    rng = random.Random(seed)
    free = [0.0] * server.workers
    heap = [(rng.expovariate(1 / think_ms), u) for u in range(users)]
    heapq.heapify(heap)
    out: list[Request] = []
    while heap:
        t, u = heapq.heappop(heap)
        start = max(t, heapq.heappop(free))
        done = server.finish_time(start, server.base_ms + rng.expovariate(1 / server.extra_ms))
        heapq.heappush(free, done)
        out.append(Request(u, t, t, done))
        nxt = done + rng.expovariate(1 / think_ms)
        if nxt < duration_ms:
            heapq.heappush(heap, (nxt, u))
    return out


def max_in_system(requests: list[Request]) -> int:
    """Largest number of requests sent but not finished at any moment."""
    events = sorted([(r.sent_ms, 1) for r in requests] + [(r.done_ms, -1) for r in requests],
                    key=lambda e: (e[0], e[1]))
    level = peak = 0
    for _, d in events:
        level += d
        peak = max(peak, level)
    return peak


def summarise(latencies_ms: list[float], duration_ms: float, completed: int | None = None) -> dict:
    """Count, throughput, mean and nearest-rank percentiles of a list of latencies (ms)."""
    values = sorted(latencies_ms)
    n = len(values)

    def q(p: float) -> float:
        return values[max(1, math.ceil(p * n - 1e-9)) - 1] if n else 0.0

    return {"count": n, "throughput_per_s": (completed if completed is not None else n) / duration_ms * 1000,
            "mean_ms": sum(values) / n if n else 0.0, "p50_ms": q(0.5), "p95_ms": q(0.95), "p99_ms": q(0.99),
            "p99_9_ms": q(0.999), "max_ms": values[-1] if n else 0.0}
