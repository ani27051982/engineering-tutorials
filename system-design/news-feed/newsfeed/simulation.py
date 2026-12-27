"""Deterministic load test on a virtual clock: push vs pull vs hybrid, and the hybrid under stress.

The simulation drives the *real* code of this folder (``ScaledFeed`` with
its sharded timeline cache and partitioned fan-out queue, ``PullFeed``,
``PostStore``, ``FollowGraph``, ``RankingPipeline`` with its circuit breaker,
the threshold chooser) with a modelled workload. Only time is simulated, so
a run of tens of thousands of feed reads finishes in about a second and
prints the same numbers on every machine.

Model (times in milliseconds):

* **Social graph**: ``users`` accounts. Each follows an exponentially
  distributed number of accounts (mean ``mean_follows``), picked with
  probability proportional to ``1 / rank ** popularity_s``. That gives a
  power-law follower count: a few accounts are followed by most users, most
  by a handful.
* **Load**: posts and feed reads arrive as Poisson processes
  (``post_rate``, ``read_rate`` per second). Popular accounts post more
  (Zipf ``poster_s`` over popularity rank); who reads is independent of
  popularity (Zipf ``reader_s`` over a shuffled order), so a few heavy
  readers refresh often and many users read rarely.
* **Fan-out workers**: ``workers`` servers drain ``partitions`` queue
  partitions (partition p belongs to worker p mod workers). A task of n
  followers takes ``task_ms + n * write_ms``. The task's timeline writes
  happen when it *finishes*, so the time from publish to write is the
  follower's **freshness lag** (queueing plus work). Posts read from the
  pull path have lag 0, or with the hot cache the time until the copy that
  was made before the post runs out.
* **Rates** are counts inside the measured window divided by its length. The
  run goes on after the window until the queue is empty, so that the lag of
  every post is known, but the writes done in that tail are not counted.
* **Feed read latency**: one timeline-cache round trip (0.5 ms + jitter); on
  a miss, the rebuild reads every pushed followee's timeline from the post
  store in parallel batches of ``FANIN`` (1 ms + jitter per batch); pulled
  timelines the same way; merging costs 2 us per post scanned; the feature
  store call costs 2 ms + exponential(1 ms), and a ``feature_slow_rate``
  share of calls take ``feature_slow_ms`` more. The pipeline waits at most
  ``feature_timeout_ms`` and then ranks by recency. The client gives up after
  ``deadline_ms``: such a read is an error.
* The first ``warmup_s`` seconds run the same workload unmeasured, so
  timelines and the active-user set are in a steady state when measurement
  starts.

Each stream of randomness has its own seeded generator, so two
configurations see exactly the same graph, posts and reads ("common random
numbers") and differ only in what is being compared.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import heapq
import itertools
import math
import random
from dataclasses import asdict, dataclass, replace

from newsfeed.clock import FakeClock, SequentialIds
from newsfeed.fanout_read import PullFeed
from newsfeed.model import FollowGraph, PostStore
from newsfeed.pipeline import CircuitBreaker, FeatureStore, RankingPipeline
from newsfeed.ranking import AffinityStore, FeedRanker
from newsfeed.scaled import ScaledFeed
from newsfeed.threshold import UnitCosts, choose_threshold, threshold_costs

CACHE_RTT_MS = 0.5
CACHE_JITTER_MS = 0.1
STORE_RTT_MS = 1.0
STORE_JITTER_MS = 0.5
FANIN = 32  # timelines fetched in parallel per round trip
MERGE_US_PER_POST = 2.0
RANK_MS = 0.3
FEATURE_BASE_MS = 2.0
FEATURE_JITTER_MS = 1.0
START_MS = 1_700_000_000_000

#: Candidate thresholds for the measured choice (the last one pushes everybody).
THRESHOLDS = (10, 25, 50, 100, 200, 400, 800, 1_600, 100_000)


@dataclass(frozen=True)
class SimConfig:
    """One load-test configuration."""

    name: str
    strategy: str = "hybrid"  # push | pull | hybrid
    threshold: int | None = None  # hybrid: None = chosen from measured cost
    users: int = 2_000
    mean_follows: int = 30
    popularity_s: float = 1.0
    poster_s: float = 0.9
    reader_s: float = 0.9
    post_rate: float = 200.0
    read_rate: float = 500.0
    warmup_s: float = 2.0
    duration_s: float = 8.0
    feed_limit: int = 20
    candidates: int = 50
    shards: int = 8
    max_len: int = 200
    ttl_ms: int | None = None  # cache timelines only for users who read within this window
    warm_on_open: bool = False  # warm-up rebuild when the app opens, 300 ms before the first read
    session_gap_ms: int = 1_000  # a read this long after the user's previous read starts a session
    partitions: int = 16
    workers: int = 4
    queue_capacity: int = 1_000_000  # tasks per partition
    batch_size: int = 100
    write_ms: float = 0.02
    task_ms: float = 0.5
    feature_slow_rate: float = 0.0
    feature_slow_ms: float = 200.0
    feature_timeout_ms: float | None = 30.0
    breaker: bool = False
    feature_down_s: tuple[float, float] | None = None  # every feature call times out in this window
    fail_shard_at_s: float | None = None
    hot_cache_ttl_ms: int | None = None
    deadline_ms: float = 100.0
    seed: int = 11


# ---------------------------------------------------------------------------
# Workload
# ---------------------------------------------------------------------------
def _name(i: int) -> str:
    return f"u{i:05d}"


def _zipf_cum(n: int, s: float) -> list[float]:
    return list(itertools.accumulate(1.0 / (i + 1) ** s for i in range(n)))


def build_graph(cfg: SimConfig) -> FollowGraph:
    """The power-law follow graph (user ``u00000`` is the most popular)."""
    rng = random.Random(cfg.seed)
    cum = _zipf_cum(cfg.users, cfg.popularity_s)
    graph = FollowGraph()
    for i in range(cfg.users):
        k = min(cfg.users - 1, max(3, round(rng.expovariate(1.0 / cfg.mean_follows))))
        picks = dict.fromkeys(rng.choices(range(cfg.users), cum_weights=cum, k=k * 2 + 10))
        picks.pop(i, None)
        for j in list(picks)[:k]:
            graph.follow(_name(i), _name(j))
    return graph


def arrivals(cfg: SimConfig) -> list[tuple[float, str, str]]:
    """``(time_ms, "post" | "read", user)`` for warm-up and measurement, time-ordered.

    Times are relative to the start of measurement (warm-up is negative).
    """
    rng_p, rng_r = random.Random(cfg.seed + 1), random.Random(cfg.seed + 2)
    post_cum = _zipf_cum(cfg.users, cfg.poster_s)
    readers = list(range(cfg.users))
    random.Random(cfg.seed + 3).shuffle(readers)
    read_cum = _zipf_cum(cfg.users, cfg.reader_s)
    start, end = -cfg.warmup_s * 1000.0, cfg.duration_s * 1000.0
    out = []
    for kind, rate, rng in (("post", cfg.post_rate, rng_p), ("read", cfg.read_rate, rng_r)):
        t = start
        while True:
            t += rng.expovariate(rate / 1000.0)
            if t >= end:
                break
            if kind == "post":
                user = rng.choices(range(cfg.users), cum_weights=post_cum)[0]
            else:
                user = readers[bisect.bisect_left(read_cum, rng.random() * read_cum[-1])]
            out.append((t, kind, _name(user)))
    out.sort(key=lambda e: (e[0], e[1]))
    return out


def measured_threshold(cfg: SimConfig, graph: FollowGraph, events: list) -> tuple[int, list[dict]]:
    """Pick the hybrid threshold from the measured window's own events and the unit costs below."""
    costs = UnitCosts(write_us=cfg.write_ms * 1000, timeline_read_us=250.0)
    stream = [(kind, user) for t, kind, user in events if t >= 0]
    rows = threshold_costs(graph, stream, THRESHOLDS, costs, cfg.duration_s)
    return choose_threshold(rows), rows


def _quantiles(samples: list[float], zeros: int = 0) -> dict[str, float]:
    """Nearest-rank p50/p95/p99 of ``samples`` plus ``zeros`` extra zero samples."""
    data = sorted(samples)
    n = len(data) + zeros
    out = {}
    for q in (0.5, 0.95, 0.99):
        if n == 0:
            out[f"p{round(q * 100)}"] = 0.0
            continue
        rank = max(1, math.ceil(q * n))
        out[f"p{round(q * 100)}"] = 0.0 if rank <= zeros else round(data[rank - zeros - 1], 3)
    return out


# ---------------------------------------------------------------------------
# The simulation
# ---------------------------------------------------------------------------
def simulate(cfg: SimConfig, graph: FollowGraph | None = None, events: list | None = None) -> dict:
    """Run one configuration and return its numbers (JSON-able, rounded)."""
    graph = graph if graph is not None else build_graph(cfg)
    events = events if events is not None else arrivals(cfg)
    threshold, cost_rows = cfg.threshold, None
    if cfg.strategy == "hybrid" and threshold is None:
        threshold, cost_rows = measured_threshold(cfg, graph, events)

    clock = FakeClock(START_MS - int(cfg.warmup_s * 1000))
    store = PostStore(clock, SequentialIds())
    measuring = False  # counters below are filled during measurement only
    store_reads: dict[str, int] = {}
    recent = store.recent

    def counted_recent(author, limit, as_of=None):
        if measuring:
            store_reads[author] = store_reads.get(author, 0) + 1
        return recent(author, limit, as_of)

    store.recent = counted_recent  # count post-store timeline reads per author (hot keys)

    if cfg.strategy == "pull":
        feed = PullFeed(store, graph)
        scaled = None
    else:
        t = cfg.users + 1 if cfg.strategy == "push" else threshold
        feed = scaled = ScaledFeed(
            store, graph, clock, celebrity_threshold=t, shards=cfg.shards, max_len=cfg.max_len,
            ttl_ms=cfg.ttl_ms, partitions=cfg.partitions, queue_capacity=cfg.queue_capacity,
            batch_size=cfg.batch_size, workers=cfg.workers, hot_cache_ttl_ms=cfg.hot_cache_ttl_ms,
            hot_cache_depth=2 * cfg.candidates,
        )

    lat_rng = random.Random(cfg.seed + 4)
    feat_rng = random.Random(cfg.seed + 5)
    down = None if cfg.feature_down_s is None else (START_MS + cfg.feature_down_s[0] * 1000,
                                                    START_MS + cfg.feature_down_s[1] * 1000)

    def feature_latency() -> float:
        if down is not None and down[0] <= clock.now_ms() < down[1]:
            return 10_000.0  # the store does not answer at all
        extra = cfg.feature_slow_ms if feat_rng.random() < cfg.feature_slow_rate else 0.0
        return FEATURE_BASE_MS + feat_rng.expovariate(1.0 / FEATURE_JITTER_MS) + extra

    ranker = FeedRanker(AffinityStore())
    pipeline = RankingPipeline(
        ranker, FeatureStore(ranker.affinity, feature_latency), cfg.feature_timeout_ms,
        CircuitBreaker(clock, failures=5, cooldown_ms=500) if cfg.breaker else None,
    )

    read_lat: list[float] = []
    lags: list[float] = []
    lag_zeros = 0
    totals = {"reads": 0, "errors": 0, "posts": 0, "degraded": 0, "misses": 0}
    writes_at_start, writes_at_end = 0, None
    end_ms = cfg.duration_s * 1000.0

    def on_write(task, user) -> None:
        if measuring:
            lags.append(clock.now_ms() + frac[0] - task.created_at)

    frac = [0.0]  # sub-millisecond part of the current event time (the clock holds integers)
    if scaled is not None:
        scaled.on_write = on_write

    # Event heap: (time, seq, kind, data). Kinds: post, read, warm, done, fail.
    heap: list[tuple[float, int, str, tuple]] = []
    seq = itertools.count()
    for t, kind, user in events:
        heap.append((t, next(seq), kind, (user,)))
    if cfg.warm_on_open:
        last: dict[str, float] = {}
        for t, kind, user in events:
            if kind == "read":
                if t - last.get(user, -1e18) > cfg.session_gap_ms:
                    heap.append((t - 300.0, next(seq), "warm", (user,)))
                last[user] = t
    if cfg.fail_shard_at_s is not None:
        heap.append((cfg.fail_shard_at_s * 1000.0, next(seq), "fail", ()))
    heapq.heapify(heap)

    base = {"spilled": 0, "fallbacks": {}, "stale": 0, "pulled": 0}
    worker_busy = [False] * (len(scaled.workers) if scaled else 0)

    def kick() -> None:
        """Start every idle worker that has a task waiting on one of its partitions."""
        for i, worker in enumerate(scaled.workers):
            if worker_busy[i]:
                continue
            polled = worker.next_task()
            if polled is None:
                continue
            _, task = polled
            work = cfg.task_ms + cfg.write_ms * (len(task.users) if task.kind != "backfill" else cfg.max_len)
            worker_busy[i] = True
            heapq.heappush(heap, (now + work, next(seq), "done", (i, polled)))

    if scaled is not None and scaled.cache_everyone:
        for u in graph.users():
            scaled.warm(u)  # every user starts with a (complete, empty) timeline

    now = heap[0][0] if heap else 0.0
    while heap:
        now, _, kind, data = heapq.heappop(heap)
        ms = START_MS + now
        if int(ms) > clock.now_ms():
            clock.advance(int(ms) - clock.now_ms())
        frac[0] = ms - int(ms)
        if not measuring and now >= 0:
            measuring = True
            writes_at_start = scaled.cache.stats.writes if scaled else 0
            base = {"misses": scaled.cache.stats.misses if scaled else 0,
                    "queue_rejected": scaled.queue.stats.rejected if scaled else 0,
                    "spilled": scaled.spilled_posts if scaled else 0,
                    "fallbacks": dict(pipeline.fallbacks),
                    "stale": scaled.hot_stale_reads if scaled else 0,
                    "pulled": scaled.pulled_reads if scaled else 0}
        if writes_at_end is None and now >= end_ms:
            writes_at_end = scaled.cache.stats.writes if scaled else 0  # the queue's tail is outside the window
        if kind == "done":
            i, (partition, task) = data
            scaled.workers[i].run_task(partition, task)
            worker_busy[i] = False
            kick()
        elif kind == "post":
            post = store.publish(data[0], "p")
            feed.on_publish(post)
            if measuring:
                totals["posts"] += 1
                if scaled is None or post.author in scaled._pulled:
                    # Read live: visible at once, or when the hot copy made before this post runs out.
                    late = scaled.hot.stale_for_ms(post.author) if scaled is not None and scaled.hot else 0
                    if late:
                        lags.extend([float(late)] * graph.follower_count(post.author))
                    else:
                        lag_zeros += graph.follower_count(post.author)
            if scaled is not None:
                kick()
        elif kind == "warm":
            scaled.warm(data[0])
        elif kind == "fail":
            scaled.cache.fail_shard(sorted(scaled.cache.shards)[-1])
        else:  # read
            user = data[0]
            before_reads = feed.counters.timeline_reads
            before_scanned = feed.counters.posts_scanned
            before_rebuild = scaled.rebuild_reads if scaled else 0
            before_miss = scaled.cache.stats.misses if scaled else 0
            as_of = clock.now_ms()
            candidates = feed.read(user, cfg.candidates, as_of)
            result = pipeline.rank(user, candidates, as_of)
            if not measuring:
                continue
            latency = 0.0
            if scaled is not None:
                latency += CACHE_RTT_MS + lat_rng.expovariate(1.0 / CACHE_JITTER_MS)
                rebuilt = scaled.rebuild_reads - before_rebuild
                if scaled.cache.stats.misses > before_miss:
                    totals["misses"] += 1
                    latency += math.ceil(rebuilt / FANIN) * (STORE_RTT_MS + lat_rng.expovariate(1 / STORE_JITTER_MS))
                    latency += CACHE_RTT_MS  # write the rebuilt timeline back
            pulled = feed.counters.timeline_reads - before_reads
            if pulled:
                latency += math.ceil(pulled / FANIN) * (STORE_RTT_MS + lat_rng.expovariate(1 / STORE_JITTER_MS))
            latency += (feed.counters.posts_scanned - before_scanned) * MERGE_US_PER_POST / 1000
            latency += result.latency_ms + RANK_MS
            totals["reads"] += 1
            if result.recency_only:
                totals["degraded"] += 1
            if latency > cfg.deadline_ms:
                totals["errors"] += 1
                latency = cfg.deadline_ms
            read_lat.append(latency)

    if writes_at_end is None:
        writes_at_end = scaled.cache.stats.writes if scaled else 0
    duration = cfg.duration_s
    reads = totals["reads"]
    hottest = max(store_reads.items(), key=lambda kv: (kv[1], kv[0]), default=("-", 0))
    result = {
        "config": asdict(cfg),
        "threshold": threshold if cfg.strategy == "hybrid" else None,
        "reads": reads,
        "posts": totals["posts"],
        "served_per_s": round((reads - totals["errors"]) / duration),
        "error_rate": round(totals["errors"] / reads, 4) if reads else 0.0,
        "read_latency_ms": _quantiles(read_lat),
        "cache_writes_per_s": round((writes_at_end - writes_at_start) / duration),
        "freshness_lag_ms": _quantiles(lags, lag_zeros),
        "timeline_memory_mb": round(scaled.cache.memory_bytes() / 1e6, 3) if scaled else 0.0,
        "timelines_cached": scaled.cache.timelines() if scaled else 0,
        "store_reads_per_s": round(sum(store_reads.values()) / duration),
        "hottest_author": hottest[0],
        "hottest_author_reads_per_s": round(hottest[1] / duration),
        "cache_misses": totals["misses"],
        "degraded_rate": round(totals["degraded"] / reads, 4) if reads else 0.0,
        "spilled_posts": (scaled.spilled_posts - base["spilled"]) if scaled else 0,
        # Whole run, warm-up included: a spilled author stays on the pull path.
        "spilled_authors": sum(1 for a in scaled.pulled_authors if not scaled.is_celebrity(a)) if scaled else 0,
        "fallbacks": {k: v - base["fallbacks"].get(k, 0) for k, v in sorted(pipeline.fallbacks.items())},
        "pulled_timeline_reads": (scaled.pulled_reads - base["pulled"]) if scaled else 0,
        "hot_cache_stale_reads": (scaled.hot_stale_reads - base["stale"]) if scaled else 0,
    }
    if scaled is not None:
        writes = scaled.cache.shard_writes()
        mean = sum(writes.values()) / len(writes)
        result["shard_write_skew"] = round(max(writes.values()) / mean, 3) if mean else 0.0
    if cost_rows is not None:
        result["threshold_costs"] = cost_rows
    return result


# ---------------------------------------------------------------------------
# The configurations printed by ``make load-test`` and stored in the golden file.
# ---------------------------------------------------------------------------
BASE = SimConfig("hybrid (measured threshold)")

STRATEGIES = [
    replace(BASE, name="push (fan-out on write)", strategy="push"),
    replace(BASE, name="pull (fan-out on read)", strategy="pull"),
    BASE,
]

OPERATIONS = [
    replace(BASE, name="timelines for active users only", ttl_ms=2_000),
    replace(BASE, name="active users only + warm-up on app open", ttl_ms=2_000, warm_on_open=True),
    replace(BASE, name="1 of 8 cache shards lost at 5 s", fail_shard_at_s=5.0),
    replace(BASE, name="slow writes, 1 worker, unbounded queue", workers=1, write_ms=0.05),
    replace(BASE, name="slow writes, 1 worker, 20 tasks per partition", workers=1, write_ms=0.05,
            queue_capacity=20),
    replace(BASE, name="hot celebrity timelines cached 250 ms", hot_cache_ttl_ms=250),
]

DEGRADATION = [
    replace(BASE, name="feature store: 3% slow calls, no timeout", feature_slow_rate=0.03,
            feature_timeout_ms=None),
    replace(BASE, name="3% slow calls, 30 ms timeout + recency fallback", feature_slow_rate=0.03),
    replace(BASE, name="store down 2 s, timeout only", feature_down_s=(4.0, 6.0)),
    replace(BASE, name="store down 2 s, timeout + circuit breaker", feature_down_s=(4.0, 6.0), breaker=True),
]


def run_all() -> dict:
    """Every load-test configuration (used by ``make load-test`` and the golden file).

    All configurations share one graph and one event stream, and every
    hybrid variant uses the threshold measured for the baseline, so a row
    differs from the baseline only in the knob its name says.
    """
    graph, events = build_graph(BASE), arrivals(BASE)
    threshold, _ = measured_threshold(BASE, graph, events)

    def fixed(configs: list[SimConfig]) -> list[SimConfig]:
        return [replace(c, threshold=threshold) if c.threshold is None else c for c in configs]

    followers = sorted((graph.follower_count(u) for u in graph.users()), reverse=True)
    return {
        "workload": {
            "users": BASE.users,
            "edges": sum(followers),
            "max_followers": followers[0],
            "median_followers": followers[len(followers) // 2],
            "accounts_with_1000_plus_followers": sum(1 for f in followers if f >= 1_000),
            "posts_per_s": BASE.post_rate,
            "reads_per_s": BASE.read_rate,
        },
        "strategies": [simulate(c, graph, events) for c in STRATEGIES],
        "operations": [simulate(c, graph, events) for c in fixed(OPERATIONS)],
        "degradation": [simulate(c, graph, events) for c in fixed(DEGRADATION)],
    }
