"""The tail at scale: fan-out makes rare slowness common; hedged and tied requests cut it.

**Fan-out.** A request that waits for all of ``N`` backends is as slow as
the slowest. If each backend is slow (above its own p99) 1% of the time,
independently, the whole request is slow with probability ``1 - 0.99^N``:
9.6% for 10 backends, 63% for 100. Put the other way, the p99 of the whole
is the ``0.99^(1/N)`` quantile of one backend: p99.9 for N = 10, p99.99 for
N = 100. Dean and Barroso's "The Tail at Scale" (CACM 2013) made this
argument with a 1-in-100 chance of a 1 s answer.

**Hedged request.** Send to one replica; if no answer after ``d`` (for
example the p95), send the same request to a second replica and take
whichever answers first, cancelling the other if it has not started. Costs
about ``1 - quantile(d)`` extra requests (5% for d = p95).

**Tied request.** Enqueue on two replicas at once, each copy knowing about
the other; the replica that *starts* it first sends a cancel to the other,
which arrives after a small network delay. Only the queueing delay is
raced, and the duplicate work is only the overlap window.

The cluster model: ``servers`` FIFO single-worker servers, Poisson arrivals
to a random server, service ``base + Exp(extra)`` and, with probability
``slow_p``, a slow request of ``slow_ms`` (a cache miss to disk, a GC pause)
that also delays everything queued behind it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import math
import random
from collections import deque
from dataclasses import dataclass

from latency.sketches import exact_quantile


# ---------------------------------------------------------------------------
# Fan-out
# ---------------------------------------------------------------------------
def p_any_slow(n: int, q: float = 0.99) -> float:
    """Chance that at least one of ``n`` independent backends is above its ``q`` quantile."""
    return 1 - q ** n


def leaf_quantile_for_root(n: int, q: float = 0.99) -> float:
    """The backend quantile that equals the fan-out request's ``q`` quantile: ``q^(1/n)``."""
    return q ** (1 / n)


def leaf_latency(rng: random.Random, slow_p: float = 0.01) -> float:
    """One backend answer in ms: lognormal around 10 ms, and 1 in 100 takes about 1 s."""
    if rng.random() < slow_p:
        return 1000 * rng.lognormvariate(0, 0.1)
    return 10 * rng.lognormvariate(0, 0.25)


def simulate_fanout(n: int, requests: int, seed: int, slow_p: float = 0.01, slow_ms: float = 100.0) -> dict:
    """Root latency = slowest of ``n`` leaves, over ``requests`` root requests.

    A leaf answer is *slow* above ``slow_ms`` (the 1-in-100 tail); the root is
    slow when any leaf is, which should happen ``1 - (1 - slow_p)^n`` of the time.
    """
    rng = random.Random(seed)
    leaves: list[float] = []
    roots: list[float] = []
    for _ in range(requests):
        worst = 0.0
        for _ in range(n):
            v = leaf_latency(rng, slow_p)
            leaves.append(v)
            if v > worst:
                worst = v
        roots.append(worst)
    leaves.sort()
    roots.sort()
    q = leaf_quantile_for_root(n)
    return {
        "fanout": n,
        "root_requests": requests,
        "leaf_p50_ms": exact_quantile(leaves, 0.5),
        "share_of_leaves_slow": sum(1 for v in leaves if v > slow_ms) / len(leaves),
        "root_p50_ms": exact_quantile(roots, 0.5),
        "root_p99_ms": exact_quantile(roots, 0.99),
        "share_of_roots_slow": sum(1 for r in roots if r > slow_ms) / requests,
        "predicted_share_of_roots_slow": p_any_slow(n, 1 - slow_p),
        "leaf_quantile_matching_root_p99": q,
        "leaf_value_at_that_quantile_ms": exact_quantile(leaves, q),
    }


# ---------------------------------------------------------------------------
# Hedged and tied requests in a cluster of queues
# ---------------------------------------------------------------------------
@dataclass
class ClusterModel:
    """FIFO single-worker servers with an occasional slow request."""

    servers: int = 20
    base_ms: float = 0.5
    extra_ms: float = 0.5
    slow_p: float = 0.01
    slow_ms: float = 50.0

    @property
    def mean_service_ms(self) -> float:
        """Mean service time including the slow requests."""
        return self.base_ms + self.extra_ms + self.slow_p * self.slow_ms

    def rate_for_utilisation(self, rho: float) -> float:
        """Arrivals per second that load every server to ``rho`` (without duplicates)."""
        return rho * self.servers / self.mean_service_ms * 1000


@dataclass
class _Task:
    req: int
    server: int
    work: float
    twin: _Task | None = None
    cancelled: bool = False
    started: bool = False
    done: bool = False


def simulate_cluster(model: ClusterModel, rate_per_s: float, duration_ms: float, seed: int,
                     policy: str = "none", hedge_after_ms: float = 0.0, cancel_delay_ms: float = 0.2,
                     quantiles: tuple[float, ...] = ()) -> dict:
    """Run one policy: ``"none"``, ``"hedged"`` or ``"tied"``.

    * hedged: a second copy goes to another random server ``hedge_after_ms``
      after the first if the first has not finished; when one copy finishes,
      the other is cancelled if still queued (work already started runs on).
    * tied: both copies are enqueued at once; when one starts, it cancels its
      twin ``cancel_delay_ms`` later (if the twin started meanwhile, both run).

    The work of each copy is drawn independently (a slow request is a slow
    *server moment*, not a property of the request). Returns latency
    percentiles and ``extra_work``: how many extra copies a server really
    started, per request (a copy that has started runs to its end).
    """
    if policy not in ("none", "hedged", "tied"):
        raise ValueError(policy)
    rng = random.Random(seed)
    queues: list[deque[_Task]] = [deque() for _ in range(model.servers)]
    busy = [False] * model.servers
    events: list[tuple[float, int, str, object]] = []
    seq = 0

    def push(t: float, kind: str, obj) -> None:
        nonlocal seq
        heapq.heappush(events, (t, seq, kind, obj))
        seq += 1

    def work() -> float:
        if rng.random() < model.slow_p:
            return model.slow_ms
        return model.base_ms + rng.expovariate(1 / model.extra_ms)

    arrival: dict[int, float] = {}
    finished: dict[int, float] = {}
    executed = 0
    copies = 0

    def enqueue(t: float, task: _Task) -> None:
        nonlocal copies
        copies += 1
        queues[task.server].append(task)
        if not busy[task.server]:
            start_next(t, task.server)

    def start_next(t: float, server: int) -> None:
        nonlocal executed
        q = queues[server]
        while q and q[0].cancelled:
            q.popleft()
        if not q:
            busy[server] = False
            return
        task = q.popleft()
        task.started = True
        busy[server] = True
        executed += 1
        push(t + task.work, "finish", task)
        if policy == "tied" and task.twin is not None:
            push(t + cancel_delay_ms, "cancel", task.twin)

    def other_server(first: int) -> int:
        s = rng.randrange(model.servers - 1)
        return s + 1 if s >= first else s

    gap = 1000 / rate_per_s
    t = rng.expovariate(1 / gap)
    req = 0
    while t < duration_ms:
        push(t, "arrive", req)
        req += 1
        t += rng.expovariate(1 / gap)

    while events:
        t, _, kind, obj = heapq.heappop(events)
        if kind == "arrive":
            r = obj
            arrival[r] = t
            a = _Task(r, rng.randrange(model.servers), work())
            if policy == "tied":
                b = _Task(r, other_server(a.server), work(), twin=a)
                a.twin = b
                enqueue(t, a)
                enqueue(t, b)
            else:
                enqueue(t, a)
                if policy == "hedged":
                    push(t + hedge_after_ms, "hedge", a)
        elif kind == "hedge":
            a = obj
            if a.req not in finished:
                b = _Task(a.req, other_server(a.server), work(), twin=a)
                a.twin = b
                enqueue(t, b)
        elif kind == "cancel":
            task = obj
            if not task.started:
                task.cancelled = True
        elif kind == "finish":
            task = obj
            task.done = True
            if task.req not in finished:
                finished[task.req] = t
                if task.twin is not None and not task.twin.started:
                    task.twin.cancelled = True
            start_next(t, task.server)

    lat = sorted(finished[r] - arrival[r] for r in finished)
    n = len(lat)
    return {
        "policy": policy,
        "requests": n,
        "offered_utilisation": rate_per_s * model.mean_service_ms / 1000 / model.servers,
        "p50_ms": exact_quantile(lat, 0.5),
        "p95_ms": exact_quantile(lat, 0.95),
        "p99_ms": exact_quantile(lat, 0.99),
        "p99_9_ms": exact_quantile(lat, 0.999),
        "mean_ms": sum(lat) / n,
        "copies_sent_per_request": copies / n,
        "extra_work": executed / n - 1,
        "extra_quantiles": {q: exact_quantile(lat, q) for q in quantiles},
    }


def hedging_comparison(model: ClusterModel, utilisations: tuple[float, ...], duration_ms: float,
                       seed: int) -> list[dict]:
    """For each utilisation: no hedging, hedged at the baseline p95 and p90, and tied requests.

    The hedge delay is a quantile of the un-hedged run, which is what a
    client would learn from its own latency metrics.
    """
    rows = []
    for rho in utilisations:
        rate = model.rate_for_utilisation(rho)
        base = simulate_cluster(model, rate, duration_ms, seed, quantiles=(0.90,))
        p90 = base.pop("extra_quantiles")[0.90]
        base["name"], base["hedge_after_ms"] = "none", None
        runs = [base]
        for name, delay in (("hedged at p95", base["p95_ms"]), ("hedged at p90", p90)):
            r = simulate_cluster(model, rate, duration_ms, seed, "hedged", hedge_after_ms=delay)
            r.pop("extra_quantiles")
            r["name"], r["hedge_after_ms"] = name, delay
            runs.append(r)
        tied = simulate_cluster(model, rate, duration_ms, seed, "tied")
        tied.pop("extra_quantiles")
        tied["name"], tied["hedge_after_ms"] = "tied", None
        runs.append(tied)
        for r in runs:
            r["utilisation"] = rho
            rows.append(r)
    return rows


def round_floats(obj, digits: int = 4):
    """Round every float in a nested structure (golden files must not depend on the last bits)."""
    if isinstance(obj, float):
        if math.isinf(obj) or math.isnan(obj):
            return str(obj)
        return round(obj, digits)
    if isinstance(obj, dict):
        return {k: round_floats(v, digits) for k, v in obj.items()}
    if isinstance(obj, (list, tuple)):
        return [round_floats(v, digits) for v in obj]
    return obj
