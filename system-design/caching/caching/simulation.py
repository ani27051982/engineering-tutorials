"""Deterministic load test on a virtual clock: cache policy, size and failures vs latency.

The simulation drives the *real* cache classes of this folder (LRUCache,
LFUCache, TinyLFUCache, ShardedCache), the real retry helper and the real
latency histogram with a modelled workload. Only time is simulated, so a run
of 120,000 requests at 40,000 requests per second finishes in a second or two
and prints the same numbers on every machine.

Model (all times in milliseconds):

* Arrivals: a Poisson process at ``qps`` (exponential gaps).
* Keys: Zipf(``zipf_s``) over ``keys`` distinct keys (:mod:`caching.workload`).
* Cache lookup: 0.2 ms + exponential(0.05 ms), the round trip to Redis or
  memcached in the same zone. Fills happen when the database answers, not at
  the miss, so concurrent misses on one key all reach the database (no
  single-flight here; the stampede lesson covers that).
* Database: ``db_connections`` servers in front of one FIFO queue (an M/G/c
  queue). Each query takes 1.0 ms + exponential(1.5 ms), so 32 connections
  serve about 12,800 queries per second. A query that would wait more than
  ``db_queue_timeout_ms`` for a connection gives up after that time without
  running (load shedding), so a shed request ends with an error after 50 ms;
  one that runs past ``db_timeout_ms`` in total is a client
  timeout, although the database still did the work. A query fails outright
  with probability ``db_failure_rate``.
* Retries: up to ``retries`` extra attempts with full-jitter backoff
  (:func:`caching.resilience.backoff_delay`, base 5 ms, cap 50 ms),
  optionally limited by a :class:`caching.resilience.RetryBudget`.
* A warm-up of ``warmup_s`` replays the workload into the cache only (no
  database), as if the cache had been serving for a while; then
  ``duration_s`` is measured.
* ``fail_node_at_s`` crashes one node of a sharded cache mid-run and the
  per-window table shows the database spike and the recovery.

Each stream of randomness has its own seeded generator (arrivals, keys,
database, backoff), so two configurations see exactly the same requests
("common random numbers") and differ only in what is being compared.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import random
from dataclasses import asdict, dataclass

from caching.lfu import LFUCache
from caching.lru import LRUCache
from caching.metrics import Histogram
from caching.resilience import RetryBudget, backoff_delay
from caching.sharded import ShardedCache
from caching.tinylfu import TinyLFUCache
from caching.workload import ZipfKeys

_MISSING = object()

CACHE_RTT_MS = 0.2
CACHE_JITTER_MS = 0.05
BACKOFF_BASE_MS = 5.0
BACKOFF_CAP_MS = 50.0

#: Fine latency buckets (ms) so the histogram's Prometheus view is useful too.
_LATENCY_BUCKETS_MS = (0.25, 0.5, 1, 2, 3, 5, 7.5, 10, 15, 25, 50, 75, 100, 150, 250, 500, 1000)

POLICIES = {
    "lru": LRUCache,
    "lfu": LFUCache,
    "tinylfu": TinyLFUCache,
}


@dataclass(frozen=True)
class SimConfig:
    """One load-test configuration."""

    name: str
    policy: str = "lru"  # none | lru | lfu | tinylfu
    cache_entries: int = 2_500
    shards: int = 1
    qps: float = 40_000.0
    warmup_s: float = 1.0
    duration_s: float = 3.0
    keys: int = 50_000
    zipf_s: float = 0.99
    db_connections: int = 32
    db_base_ms: float = 1.0
    db_extra_ms: float = 1.5
    db_queue_timeout_ms: float = 50.0
    db_timeout_ms: float = 100.0
    db_failure_rate: float = 0.0
    retries: int = 0
    retry_budget: float | None = None  # max retries per request, e.g. 0.1; None = unlimited
    fail_node_at_s: float | None = None
    window_s: float = 0.5
    seed: int = 42


def _make_cache(cfg: SimConfig):
    if cfg.policy == "none":
        return None
    factory = POLICIES[cfg.policy]
    if cfg.shards > 1:
        per_node = max(1, cfg.cache_entries // cfg.shards)
        return ShardedCache([f"cache-{i}" for i in range(cfg.shards)], per_node, factory)
    return factory(cfg.cache_entries)


class _Database:
    """M/G/c queue: ``connections`` servers, FIFO, client-side timeout."""

    def __init__(self, cfg: SimConfig, rng: random.Random) -> None:
        self.cfg = cfg
        self.rng = rng
        self.free_at = [0.0] * cfg.db_connections  # min-heap of when each connection is free
        self.queries = 0

    def query(self, t: float) -> tuple[bool, float, float]:
        """Run one query arriving at ``t``. Returns ``(ok, finished_at, busy_ms)``."""
        cfg = self.cfg
        self.queries += 1
        free = heapq.heappop(self.free_at)
        start = max(t, free)
        if start - t > cfg.db_queue_timeout_ms:
            # Shed load: a query that would wait too long for a connection gives
            # up after the limit without running (pgbouncer's query_wait_timeout), so the
            # database never spends work on answers nobody waits for.
            heapq.heappush(self.free_at, free)
            return False, t + cfg.db_queue_timeout_ms, 0.0
        service = cfg.db_base_ms + self.rng.expovariate(1.0 / cfg.db_extra_ms)
        finish = start + service
        heapq.heappush(self.free_at, finish)
        failed = self.rng.random() < cfg.db_failure_rate
        if finish - t > cfg.db_timeout_ms:
            return False, t + cfg.db_timeout_ms, service  # client gave up; DB still did the work
        return (not failed), finish, service


def simulate(cfg: SimConfig) -> dict:
    """Run one configuration and return its numbers (JSON-able, rounded).

    A discrete-event loop: arrivals, database attempts (first tries and
    retries) and cache fills are processed strictly in time order from one
    event heap, so a retry scheduled 30 ms ahead queues behind the requests
    that really arrive before it.
    """
    arrivals = random.Random(cfg.seed)
    keys = ZipfKeys(cfg.keys, cfg.zipf_s, seed=cfg.seed + 1)
    db = _Database(cfg, random.Random(cfg.seed + 2))
    backoff_rng = random.Random(cfg.seed + 3)
    cache_rng = random.Random(cfg.seed + 4)
    cache = _make_cache(cfg)
    budget = RetryBudget(cfg.retry_budget) if cfg.retry_budget is not None else None
    latency = Histogram("sim_latency_ms", "request latency", _LATENCY_BUCKETS_MS, window=None)

    end_ms = cfg.duration_s * 1000.0
    window_ms = cfg.window_s * 1000.0
    n_windows = max(1, round(cfg.duration_s / cfg.window_s))
    windows = [{"requests": 0, "hits": 0, "db_queries": 0, "errors": 0} for _ in range(n_windows)]
    totals = {"requests": 0, "hits": 0, "errors": 0, "db_queries": 0, "db_busy_ms": 0.0, "retries": 0}
    failed_node = None

    def window(t: float) -> dict:
        return windows[min(int(t // window_ms), n_windows - 1)]

    def finish(arrived: float, ended: float, ok: bool) -> None:
        latency.observe(ended - arrived)
        if not ok:
            totals["errors"] += 1
            window(arrived)["errors"] += 1

    # Warm-up: replay the workload into the cache only (no database), as if
    # the cache had been serving for a while, so the tables show a warm cache.
    # (A cold one warms up within a second here: the database sheds what it
    # cannot do in time and answers the rest, and every answer fills the cache.)
    t = -cfg.warmup_s * 1000.0
    while True:
        t += arrivals.expovariate(cfg.qps / 1000.0)
        if t >= 0:
            break
        key = keys.next()
        if cache is not None and cache.get(key, _MISSING) is _MISSING:
            cache.put(key, True)
    next_arrival = t

    # Events: (time, seq, kind, data). Kinds: "db" = a database attempt,
    # "fill" = an answer arrives and is written to the cache, "fail" = node crash.
    events: list[tuple[float, int, str, tuple]] = []
    seq = 0

    def push(at: float, kind: str, data: tuple = ()) -> None:
        nonlocal seq
        seq += 1
        heapq.heappush(events, (at, seq, kind, data))

    if cfg.fail_node_at_s is not None:
        push(cfg.fail_node_at_s * 1000.0, "fail")

    while next_arrival < end_ms or events:
        if events and (next_arrival >= end_ms or events[0][0] <= next_arrival):
            now, _, kind, data = heapq.heappop(events)
            if kind == "fill":
                cache.put(data[0], True)
            elif kind == "fail":
                failed_node = sorted(cache.shards)[-1]
                cache.fail_node(failed_node)
            else:  # "db": one attempt for a request that missed
                key, arrived, attempt = data
                ok, done, busy = db.query(now)
                totals["db_queries"] += 1
                totals["db_busy_ms"] += busy
                window(min(now, end_ms - 1))["db_queries"] += 1
                if ok:
                    if cache is not None:
                        push(done, "fill", (key,))
                    finish(arrived, done, True)
                elif attempt < cfg.retries and (budget is None or budget.try_spend()):
                    totals["retries"] += 1
                    retry_at = done + backoff_delay(attempt, BACKOFF_BASE_MS, BACKOFF_CAP_MS, backoff_rng)
                    push(retry_at, "db", (key, arrived, attempt + 1))
                else:
                    finish(arrived, done, False)
            continue

        now = next_arrival
        next_arrival += arrivals.expovariate(cfg.qps / 1000.0)
        key = keys.next()
        totals["requests"] += 1
        w = window(now)
        w["requests"] += 1
        lookup = 0.0
        if cache is not None:
            lookup = CACHE_RTT_MS + cache_rng.expovariate(1.0 / CACHE_JITTER_MS)
            if cache.get(key, _MISSING) is not _MISSING:
                totals["hits"] += 1
                w["hits"] += 1
                finish(now, now + lookup, True)
                continue
        if budget is not None:
            budget.deposit()
        push(now + lookup, "db", (key, now, 0))

    duration = cfg.duration_s
    requests = totals["requests"]
    served = requests - totals["errors"]
    result = {
        "config": asdict(cfg),
        "requests": requests,
        "served_per_s": round(served / duration),
        "error_rate": round(totals["errors"] / requests, 4) if requests else 0.0,
        "hit_ratio": round(totals["hits"] / requests, 4) if requests else 0.0,
        "db_qps": round(totals["db_queries"] / duration),
        # Busy time is charged to the window a query starts in, so a saturated
        # database can read a little over 1; capped for readability.
        "db_utilization": round(min(1.0, totals["db_busy_ms"] / (cfg.db_connections * duration * 1000.0)), 3),
        "retries": totals["retries"],
        "latency_ms": {name: round(v, 3) for name, v in latency.percentiles().items()},
    }
    if cfg.fail_node_at_s is not None:
        result["failed_node"] = failed_node
        result["windows"] = [
            {
                "start_s": round(i * cfg.window_s, 3),
                "hit_ratio": round(x["hits"] / x["requests"], 4) if x["requests"] else 0.0,
                "db_qps": round(x["db_queries"] / cfg.window_s),
                "error_rate": round(x["errors"] / x["requests"], 4) if x["requests"] else 0.0,
            }
            for i, x in enumerate(windows)
        ]
    return result


# ---------------------------------------------------------------------------
# The configurations printed by ``make load-test`` and stored in the golden file.
# 50,000 keys; cache sizes are 1%, 5% and 20% of them.
# ---------------------------------------------------------------------------
POLICY_AND_SIZE = [
    SimConfig("no cache", policy="none"),
    SimConfig("LRU 1% (500)", policy="lru", cache_entries=500),
    SimConfig("LRU 5% (2,500)", policy="lru", cache_entries=2_500),
    SimConfig("LRU 20% (10,000)", policy="lru", cache_entries=10_000),
    SimConfig("LFU 5% (2,500)", policy="lfu", cache_entries=2_500),
    SimConfig("TinyLFU 5% (2,500)", policy="tinylfu", cache_entries=2_500),
]

NODE_LOSS = SimConfig("4 LRU shards, 1 lost at 1.0 s", policy="lru", cache_entries=10_000, shards=4,
                      fail_node_at_s=1.0, window_s=0.25)

FAILURES = [
    SimConfig("5% DB errors, headroom, no retry", policy="lru", cache_entries=10_000, db_failure_rate=0.05),
    SimConfig("5% DB errors, headroom, 2 retries", policy="lru", cache_entries=10_000, db_failure_rate=0.05,
              retries=2),
    SimConfig("5% DB errors, saturated, no retry", policy="lru", cache_entries=2_500, db_failure_rate=0.05),
    SimConfig("5% DB errors, saturated, 2 retries", policy="lru", cache_entries=2_500, db_failure_rate=0.05,
              retries=2),
    SimConfig("5% DB errors, saturated, 2 retries, 10% budget", policy="lru", cache_entries=2_500,
              db_failure_rate=0.05, retries=2, retry_budget=0.1),
]


def run_all() -> dict:
    """Every load-test configuration (used by ``make load-test`` and the golden file)."""
    return {
        "policy_and_size": [simulate(c) for c in POLICY_AND_SIZE],
        "node_loss": simulate(NODE_LOSS),
        "failures": [simulate(c) for c in FAILURES],
    }
