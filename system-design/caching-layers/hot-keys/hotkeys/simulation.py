"""``make load-test`` part 1: a celebrity key on a virtual clock, with and without mitigations.

A discrete-event simulation that drives the real :class:`~hotkeys.service.HotKeyService`
one request at a time, with the clock set to each arrival:

* 16 cache nodes of fixed capacity (1,000 operations/s each, queue bounded
  at 50 ms, beyond that an operation is shed and the read fails),
* 32 application servers, each with its own near cache and coalescing,
* background traffic: Poisson arrivals at 6,000 reads/s over 20,000 keys with
  Zipf skew (exponent 0.7), plus 1% writes,
* at ``celebrity_start_ms`` one new key starts receiving **50 times** the
  rate of the most popular normal key (a celebrity posts), with 2 writes/s
  to it (edits to the item).

It reports, over the celebrity window: throughput, read errors (shed by an
overloaded node), how fast the key was detected, p50/p95/p99 read latency,
the share of stale reads and how stale, and the load of every node (max
over mean, and the busiest node's utilisation). The second table hammers one
counter with likes, with one plain counter and with sharded counters.

Everything random comes from seeded generators and the clock only moves to
the next arrival, so the numbers are the same on every machine; the
regression suite compares them with ``tests/regression/golden/load_simulation.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import math
import random
from dataclasses import asdict, dataclass, replace

from hotkeys.clock import FakeClock
from hotkeys.metrics import Histogram
from hotkeys.service import Config, HotKeyService

CELEBRITY = "celebrity"


@dataclass(frozen=True)
class Workload:
    """The modelled traffic."""

    keys: int = 20_000
    zipf_s: float = 0.7
    background_rate_per_s: float = 6_000.0
    background_write_share: float = 0.01
    celebrity_factor: float = 50.0
    celebrity_writes_per_s: float = 2.0
    celebrity_start_ms: float = 2_000.0
    duration_ms: float = 6_000.0
    app_nodes: int = 32
    seed: int = 11


def zipf_cdf(n: int, s: float) -> list[float]:
    """Cumulative Zipf weights ``1/rank^s`` for ranks 1..n, normalised to end at 1."""
    acc, out = 0.0, []
    for rank in range(1, n + 1):
        acc += rank ** -s
        out.append(acc)
    return [x / acc for x in out]


def top_key_share(n: int, s: float) -> float:
    """Share of the requests that go to the most popular key."""
    return 1.0 / sum(rank ** -s for rank in range(1, n + 1))


def _pct(h: Histogram) -> dict:
    p = h.percentiles()
    return {k: round(v, 3) for k, v in p.items()}


def run_reads(name: str, overrides: dict, w: Workload = Workload()) -> dict:
    """Run one configuration of the read workload; returns its row of the table."""
    clock = FakeClock(0)
    cfg = replace(Config(app_nodes=w.app_nodes, seed=w.seed), **overrides)
    svc = HotKeyService(clock, cfg)
    rng = random.Random(w.seed)
    cdf = zipf_cdf(w.keys, w.zipf_s)
    names = [f"item-{i:05d}" for i in range(w.keys)]
    svc.warm(names)
    celebrity_rate = w.celebrity_factor * w.background_rate_per_s * top_key_share(w.keys, w.zipf_s)
    start, end = w.celebrity_start_ms, w.duration_ms

    latency = Histogram("lat", "read latency in ms", window=None)
    celeb_latency = Histogram("clat", "celebrity read latency in ms", window=None)
    stale = Histogram("stale", "staleness of stale reads in ms", window=None)
    reads = ok = errors = celeb_reads = celeb_errors = stale_reads = writes = 0
    window_ops: dict[str, int] = {}
    t = 0.0
    while True:
        rate = w.background_rate_per_s + (celebrity_rate + w.celebrity_writes_per_s if t >= start else 0.0)
        gap = -math.log(1.0 - rng.random()) / rate * 1000
        if t < start <= t + gap:  # the celebrity starts: snapshot node load, restart the draw
            t = start
            clock.set(t)
            window_ops = {n: s["ops"] + s["rejected"] for n, s in svc.shard_load().items()}
            continue
        t += gap
        if t >= end:
            break
        clock.set(t)
        u = rng.random() * rate
        app = rng.randrange(w.app_nodes)
        if u < w.background_rate_per_s:
            key = names[bisect.bisect_left(cdf, rng.random())]
            if rng.random() < w.background_write_share:
                svc.put_item(key)
                continue
        elif u < w.background_rate_per_s + celebrity_rate:
            key = CELEBRITY
        else:
            svc.put_item(CELEBRITY)
            writes += 1
            continue
        r = svc.get_item(key, app=app)
        if t < start:
            continue
        reads += 1
        celeb = key == CELEBRITY
        celeb_reads += celeb
        if r.status != "ok":
            errors += 1
            celeb_errors += celeb
            continue
        ok += 1
        latency.observe(r.latency_ms)
        if celeb:
            celeb_latency.observe(r.latency_ms)
        if r.stale_ms > 0:
            stale_reads += 1
            stale.observe(r.stale_ms)

    seconds = (end - start) / 1000
    load = {}
    for n, s in svc.shard_load().items():
        if n in window_ops or "-r" not in n:
            load[n] = (s["ops"] + s["rejected"] - window_ops.get(n, 0)) / seconds
        else:  # a replica added during the window
            load[n] = (s["ops"] + s["rejected"]) / seconds
    primaries = [load[n] for n in svc.shards]
    mean = sum(primaries) / len(primaries)
    detected = svc.first_detected.get(CELEBRITY)
    split = svc.splitter.split_keys()
    return {
        "name": name,
        "config": {k: v for k, v in asdict(cfg).items() if k in overrides},
        "reads": reads,
        "throughput_per_s": round(ok / seconds, 1),
        "errors": errors,
        "error_rate": round(errors / reads, 5) if reads else 0.0,
        "celebrity_reads": celeb_reads,
        "celebrity_errors": celeb_errors,
        "detected_after_ms": round(detected - start, 1) if detected is not None else None,
        "copies": split.get(CELEBRITY, 1),
        "latency_ms": _pct(latency),
        "celebrity_latency_ms": _pct(celeb_latency),
        "stale_reads": stale_reads,
        "stale_share": round(stale_reads / ok, 5) if ok else 0.0,
        "stale_ms": {"p99": round(stale.quantile(0.99), 1), "max": round(max(stale._samples, default=0.0), 1)},
        "node_load_per_s": {"max": round(max(primaries), 1), "mean": round(mean, 1),
                            "max_over_mean": round(max(primaries) / mean, 2) if mean else 0.0},
        "busiest_utilisation": round(max(load.values()) / cfg.capacity_per_s, 2),
        "near_hits": svc.stats["near_hits"],
        "coalesced": svc.stats["coalesced"],
        "origin_reads": svc.stats["origin_reads"],
        "copy_update_failures": svc.stats["copy_update_failures"],
        "celebrity_writes": writes,
    }


READ_CONFIGS: list[tuple[str, dict]] = [
    ("no mitigation", {"near_cache": False, "splitting": False, "coalescing": False}),
    ("request coalescing only", {"near_cache": False, "splitting": False, "coalescing": True}),
    ("near cache (500 ms TTL)", {"near_cache": True, "splitting": False, "coalescing": True}),
    ("key splitting (adaptive copies)", {"near_cache": False, "splitting": True, "coalescing": True}),
    ("near cache + key splitting", {"near_cache": True, "splitting": True, "coalescing": True}),
    ("read replicas for the hot shard (7)", {"near_cache": False, "splitting": False, "coalescing": True,
                                             "hot_replicas": 7}),
]


def run_counter(name: str, counter_shards: int, likes_per_s: float = 5_000.0, count_reads_per_s: float = 200.0,
                duration_ms: float = 3_000.0, seed: int = 5) -> dict:
    """One hot write key: likes at ``likes_per_s`` and reads of the count, on one or many sub-counters."""
    clock = FakeClock(0)
    svc = HotKeyService(clock, Config(counter_shards=counter_shards, seed=seed))
    rng = random.Random(seed)
    lat = Histogram("lat", "like latency in ms", window=None)
    rate = likes_per_s + count_reads_per_s
    t, likes, lost, lag_max, lag_sum, count_reads = 0.0, 0, 0, 0, 0, 0
    while True:
        t += -math.log(1.0 - rng.random()) / rate * 1000
        if t >= duration_ms:
            break
        clock.set(t)
        if rng.random() * rate < likes_per_s:
            status, _, ms = svc.like(CELEBRITY)
            if status == "ok":
                likes += 1
                lat.observe(ms)
            else:
                lost += 1
        else:
            shown = svc.likes(CELEBRITY)["likes"] or 0  # None until a first aggregation went through
            behind = svc.likes_exact(CELEBRITY) - shown
            count_reads += 1
            lag_max = max(lag_max, behind)
            lag_sum += behind
    seconds = duration_ms / 1000
    ops = {n: s["ops"] + s["rejected"] for n, s in svc.shard_load().items()}
    return {
        "name": name,
        "counter_shards": counter_shards,
        "likes_sent": likes + lost,
        "likes_counted": svc.likes_exact(CELEBRITY),
        "likes_lost": lost,
        "loss_rate": round(lost / (likes + lost), 5),
        "busiest_utilisation": round(max(ops.values()) / seconds / svc.cfg.capacity_per_s, 2),
        "nodes_used": sum(1 for v in ops.values() if v),
        "like_latency_ms": _pct(lat),
        "count_reads": count_reads,
        "aggregations": svc.stats["aggregations"],
        "count_behind": {"mean": round(lag_sum / count_reads, 1) if count_reads else 0.0, "max": lag_max},
        "aggregate_every_ms": svc.cfg.aggregate_every_ms,
    }


COUNTER_CONFIGS = [("one counter", 1), ("sharded counter, 4 sub-counters", 4),
                   ("sharded counter, 16 sub-counters", 16)]


def run_all(w: Workload = Workload()) -> dict:
    """Both tables, as stored in ``golden/load_simulation.json``."""
    p1 = top_key_share(w.keys, w.zipf_s)
    return {
        "workload": {**asdict(w), "top_key_rate_per_s": round(w.background_rate_per_s * p1, 1),
                     "celebrity_rate_per_s": round(w.celebrity_factor * w.background_rate_per_s * p1, 1),
                     "node_capacity_per_s": Config().capacity_per_s, "nodes": Config().shards,
                     "hot_threshold_per_s": Config().detect_threshold * Config().capacity_per_s},
        "reads": [run_reads(name, overrides, w) for name, overrides in READ_CONFIGS],
        "counter": [run_counter(name, n) for name, n in COUNTER_CONFIGS],
    }
