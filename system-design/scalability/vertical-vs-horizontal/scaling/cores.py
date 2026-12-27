"""Measure the catalogue's throughput on 1 to 32 cores (deterministic model of one machine).

Python threads share one interpreter lock, so a real Python run cannot show
how a service scales over cores. This module runs a discrete-event model of
one machine instead, on a virtual clock, and "measures" its throughput the way
a benchmark would: every core runs requests back to back (a closed loop at
saturation) for a fixed window, and the completed requests are counted.

Each request (90% reads, 10% orders; product ids drawn from a Zipf
distribution, so a few products are hot):

1. runs ``parallel`` work on its own core (parse, validate, serialise);
2. takes the lock of its product's stripe, using the real
   :func:`scaling.catalog.stripe_of` (``stripes=1``: the global lock);
3. runs its ``critical`` section under that lock;
4. with striped locks, also bumps one shared statistics counter under a tiny
   global lock (the small serial part that striping does not remove).

**Coherence** is what turns contention into a retrograde curve. The data a
critical section touches (the lock word, the product map's buckets, the
counters) is written by every core, so its cache lines are usually dirty in
another core's cache and must be fetched across the chip first. The more
cores share the data, the more of those misses each critical section pays:
here a critical section costs ``critical * (1 + coherence * (cores - 1))``.
Contention alone (Amdahl) flattens the curve; contention whose serial part
itself grows with the core count makes it fall. With one global lock the lock
is saturated from about 8 cores on, and every extra core only makes the
serial part slower.

This is a model of a catalogue whose reads run under the lock too. The Python
service of this lesson locks a stripe only for an order or a product edit; its
reads pass the short internal locks of the cache and the store instead.

The output of :func:`measure` is the "measured" series that
:func:`scaling.usl.fit_usl` fits in example 1.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import functools
import heapq
import random
from collections import deque
from dataclasses import asdict, dataclass

from scaling.catalog import stripe_of
from scaling.usl import fit_amdahl, fit_usl

CORE_COUNTS = (1, 2, 4, 8, 16, 32)


@dataclass(frozen=True)
class CoreModel:
    """Per-request costs in milliseconds of one core (illustrative, Python-service sized)."""

    read_parallel_ms: float = 0.80
    read_critical_ms: float = 0.08
    write_parallel_ms: float = 1.20
    write_critical_ms: float = 0.40
    stats_critical_ms: float = 0.004  # the shared counter, with striped locks
    coherence: float = 0.04  # extra cost of a critical section per other core sharing the data
    write_share: float = 0.10
    products: int = 10_000
    zipf_s: float = 0.9
    jitter: float = 0.10  # +-10% on every cost so cores do not run in lockstep
    hot_share: float = 0.0  # share of all requests, reads and orders, for one product (a flash sale)


@functools.lru_cache(maxsize=8)
def zipf_cumulative(n: int, s: float) -> tuple[float, ...]:
    """Cumulative weights of a Zipf(s) distribution over ranks 1..n (for bisect sampling)."""
    total = 0.0
    out = []
    for rank in range(1, n + 1):
        total += 1.0 / rank**s
        out.append(total)
    return tuple(out)


def _draw(rng: random.Random, cum) -> int:
    return bisect.bisect_left(cum, rng.random() * cum[-1])


def measure(cores: int, stripes: int, model: CoreModel = CoreModel(), window_ms: float = 1000.0,
            warmup_ms: float = 50.0, seed: int = 11) -> dict:
    """Throughput (requests/s) of ``cores`` cores with ``stripes`` locks over ``window_ms``."""
    rng = random.Random(seed * 1009 + cores * 31 + stripes)
    cum = zipf_cumulative(model.products, model.zipf_s)
    product_ids = [f"p{i:05d}" for i in range(model.products)]
    lock_free = {}  # lock id -> True when free
    waiting: dict[object, deque] = {}
    events: list[tuple[float, int, str, int]] = []  # (time, seq, kind, core)
    seq = 0
    state = {}  # core -> (lock id, critical ms, phase)
    done = 0
    lock_wait = 0.0
    handoffs = 0
    queued_at = {}
    inflate = 1.0 + model.coherence * (cores - 1)

    def jit(ms: float) -> float:
        return ms * (1.0 + model.jitter * (2.0 * rng.random() - 1.0))

    def push(t: float, kind: str, core: int) -> None:
        nonlocal seq
        seq += 1
        heapq.heappush(events, (t, seq, kind, core))

    def start(core: int, t: float) -> None:
        write = rng.random() < model.write_share
        hot = model.hot_share and rng.random() < model.hot_share
        pid = product_ids[0] if hot else product_ids[_draw(rng, cum)]
        lock = ("stripe", stripe_of(pid, stripes)) if stripes > 1 else ("stripe", 0)
        crit = model.write_critical_ms if write else model.read_critical_ms
        par = model.write_parallel_ms if write else model.read_parallel_ms
        state[core] = [lock, jit(crit) * inflate, "data"]
        push(t + jit(par), "want", core)

    def want(core: int, t: float) -> None:
        lock = state[core][0]
        if lock_free.get(lock, True) and not waiting.get(lock):
            lock_free[lock] = False
            push(t + state[core][1], "release", core)
        else:
            waiting.setdefault(lock, deque()).append(core)
            queued_at[core] = t

    def release(core: int, t: float) -> None:
        nonlocal done, lock_wait, handoffs
        lock, _, phase = state[core]
        q = waiting.get(lock)
        if q:
            nxt = q.popleft()
            handoffs += 1
            lock_wait += t - queued_at.pop(nxt)
            push(t + state[nxt][1], "release", nxt)
        else:
            lock_free[lock] = True
        if phase == "data" and stripes > 1:
            state[core] = [("stats", 0), jit(model.stats_critical_ms) * inflate, "stats"]
            want(core, t)
            return
        if t >= warmup_ms:
            done += 1
        start(core, t)

    for core in range(cores):
        start(core, 0.0)
    end = warmup_ms + window_ms
    while events and events[0][0] <= end:
        t, _, kind, core = heapq.heappop(events)
        if kind == "want":
            want(core, t)
        else:
            release(core, t)
    throughput = done / (window_ms / 1000.0)
    return {
        "cores": cores,
        "stripes": stripes,
        "throughput_per_s": round(throughput, 1),
        "lock_wait_ms_per_request": round(lock_wait / max(1, done), 4),
        "contended_handoffs": handoffs,
    }


@functools.lru_cache(maxsize=16)
def fitted(stripes: int, model: CoreModel = CoreModel()):
    """The USL fit of :func:`scaling_curve` (cached): the capacity model the other modules use."""
    c = scaling_curve(stripes, model)
    from scaling.usl import Fit
    u = c["usl"]
    return Fit("usl", u["lam"], u["sigma"], u["kappa"], u["r2"])


def slowdown(fit, cores: int) -> float:
    """How much longer one request takes on ``cores`` busy cores than on one: ``N * X(1) / X(N)``."""
    return cores * fit.lam / fit.predict(cores)


def scaling_curve(stripes: int, model: CoreModel = CoreModel(), core_counts=CORE_COUNTS) -> dict:
    """Measure every core count and fit Amdahl and the USL to the measurements."""
    rows = [measure(n, stripes, model) for n in core_counts]
    ns = [r["cores"] for r in rows]
    xs = [r["throughput_per_s"] for r in rows]
    usl_fit, amd_fit = fit_usl(ns, xs), fit_amdahl(ns, xs)
    for r in rows:
        r["speedup"] = round(r["throughput_per_s"] / xs[0], 2)
        r["usl_fit_per_s"] = round(usl_fit.predict(r["cores"]), 1)
        r["amdahl_fit_per_s"] = round(amd_fit.predict(r["cores"]), 1)
    best = max(rows, key=lambda r: r["throughput_per_s"])
    return {
        "stripes": stripes,
        "rows": rows,
        "usl": usl_fit.as_dict(),
        "amdahl": amd_fit.as_dict(),
        "best_cores": best["cores"],
        "retrograde_from": next((r["cores"] for r in rows if r["cores"] > best["cores"]
                                 and r["throughput_per_s"] < best["throughput_per_s"]), None),
        "model": asdict(model),
    }
