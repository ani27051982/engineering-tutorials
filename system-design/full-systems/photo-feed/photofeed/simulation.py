"""Deterministic virtual-clock load test: an evening peak with a celebrity post storm.

The workload drives the **real** :class:`~photofeed.service.PhotoService`
(uploads, processing, fan-out, feed reads with ranking and privacy checks,
likes on sharded counters, the CDN) on a :class:`~photofeed.clock.FakeClock`.
The code decides *what work* each request does (how many timelines a feed
read pulls, how many feed caches a post is written to, which counter row a
like lands on, whether a media request hits the edge). A small queueing
model turns that work into latency:

* every API request pays ``api_ms`` (gateway, auth, serialisation);
* a feed read pays one cache read, then one timeline query per pulled
  author on that author's database node, then hydration, privacy checks and
  ranking per candidate; each of the 8 database nodes serves queries one at
  a time, in arrival order, so a node that gets more than it can do builds
  a queue;
* a post is processed by a pool of 6 media workers (about 350 ms for a new
  photo, 20 ms for a duplicate), then fanned out by 4 fan-out workers at
  0.25 ms per follower write, in pages of 1,000 followers. The model gives the
  pages of one post to several workers at once; the service writes them one
  after the other in one job;
* a like writes its row (0.5 ms) and then one counter row; a counter row is
  a lock held for ``counter_write_ms`` (8 ms: write plus synchronous
  replication to another zone), so a single row takes at most 125 likes/s;
* a request slower than the 1 s deadline counts as an error (a timeout).

Workload: 2,000 users following 15 to 60 others, three celebrities followed
by 90%, 50% and 30% of users, 1,000 posts of history, then 60 s of evening
peak (6 posts/s, 80 feed reads/s, likes and comments). At t = 20 s the
biggest celebrity posts; a push notification makes 80% of their followers
open the app within seconds (exponential delay, mean 4 s), everyone else
reads 3 times as often for 20 s, and 75% of the readers who see the post like
it. The other two celebrities post at 25 and 30 s. Four configurations run the same arrivals (same seed):

1. fan-out on write only (push), single-row like counters
2. fan-out on read only (pull), single-row like counters
3. hybrid fan-out (celebrities pulled), single-row like counters
4. hybrid fan-out and sharded like counters (the design of this lesson)

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import math
import random
from dataclasses import dataclass

from photofeed.client import post_photo, sample_photo
from photofeed.clock import FakeClock
from photofeed.feed import FeedConfig
from photofeed.ids import EPOCH_MS, id_shard
from photofeed.service import Config, PhotoService
from photofeed.sharding import stable_hash

T0 = EPOCH_MS + 30 * 86_400_000 + 19 * 3_600_000  # 19:00 on day 30: the evening peak


@dataclass(frozen=True)
class Workload:
    """The modelled evening peak."""

    users: int = 2_000
    follows_min: int = 15
    follows_max: int = 60
    celebrity_shares: tuple[float, ...] = (0.9, 0.5, 0.3)
    history_posts: int = 1_000
    duration_s: int = 60
    post_rate: float = 6.0
    read_rate: float = 80.0
    comment_rate: float = 2.0
    storm_at_s: int = 20
    storm_s: int = 20
    storm_read_factor: float = 3.0  # everyone's reads during the storm (people talk about it)
    notified_open_prob: float = 0.8  # a follower of the celebrity opens the push notification
    notified_delay_ms: float = 4_000.0  # mean delay before opening it (exponential)
    like_prob: float = 0.15  # a reader likes one post of the page
    storm_like_prob: float = 0.75  # a reader who sees the celebrity post likes it
    repost_prob: float = 0.03  # same photo bytes as an earlier post (dedupe)
    celebrity_threshold: int = 500
    deadline_ms: float = 1_000.0
    seed: int = 11


@dataclass(frozen=True)
class Costs:
    """Service times of the queueing model (milliseconds)."""

    api_ms: float = 1.0
    cache_read_ms: float = 0.8
    timeline_query_ms: float = 0.6
    hydrate_ms: float = 0.002
    privacy_ms: float = 0.002
    rank_ms: float = 0.01
    media_workers: int = 6
    processing_ms: float = 350.0
    dedupe_ms: float = 20.0
    upload_put_ms: float = 60.0  # 3 MB at about 400 Mbit/s, client to object storage
    fanout_workers: int = 4
    fanout_write_ms: float = 0.25
    fanout_page: int = 1_000
    like_row_ms: float = 0.5
    counter_write_ms: float = 8.0
    comment_ms: float = 1.0
    post_row_ms: float = 0.5


CONFIGS = (
    ("push only, single-row counters", "push", False),
    ("pull only, single-row counters", "pull", False),
    ("hybrid fan-out, single-row counters", "hybrid", False),
    ("hybrid fan-out, sharded counters", "hybrid", True),
)


def pct(values: list[float], q: float) -> float:
    """Nearest-rank percentile (0.0 for no values)."""
    if not values:
        return 0.0
    data = sorted(values)
    return data[max(1, math.ceil(q * len(data))) - 1]


def _lat(values: list[float]) -> dict:
    return {"p50": round(pct(values, 0.5), 2), "p95": round(pct(values, 0.95), 2), "p99": round(pct(values, 0.99), 2)}


class _Pool:
    """``n`` identical servers; a task goes to the one free first."""

    def __init__(self, n: int) -> None:
        self.free = [0.0] * n

    def run(self, at: float, service_ms: float) -> float:
        start = max(at, heapq.heappop(self.free))
        heapq.heappush(self.free, start + service_ms)
        return start + service_ms


class _Queues:
    """Single servers by key (a database node, a counter row): FIFO in arrival order."""

    def __init__(self) -> None:
        self.busy: dict = {}
        self.work: dict = {}

    def run(self, key, at: float, service_ms: float, window: tuple[float, float] | None = None) -> float:
        start = max(at, self.busy.get(key, 0.0))
        self.busy[key] = start + service_ms
        if window and window[0] <= at < window[1]:
            self.work[key] = self.work.get(key, 0.0) + service_ms
        return start + service_ms


def build_network(svc: PhotoService, wl: Workload, rng: random.Random) -> tuple[list[int], list[int]]:
    """Users, celebrities and the follow graph (most follows go to a popular minority)."""
    users = [svc.create_user(f"user{i:05d}").user_id for i in range(wl.users)]
    celebs = [svc.create_user(f"star{i}").user_id for i in range(len(wl.celebrity_shares))]
    weights = [1.0 / (1 + i) ** 0.6 for i in range(wl.users)]  # popularity of normal users
    for u in users:
        k = rng.randint(wl.follows_min, wl.follows_max)
        for v in set(rng.choices(users, weights, k=k)):
            if v != u:
                svc.graph.follow(u, v)
    for c, share in zip(celebs, wl.celebrity_shares):
        for u in users:
            if rng.random() < share:
                svc.graph.follow(u, c)
    return users, celebs


def _arrivals(rate: float, start: float, end: float, rng: random.Random) -> list[float]:
    out, t = [], start
    while True:
        t += rng.expovariate(rate) * 1000
        if t >= end:
            return out
        out.append(t)


def run_config(name: str, strategy: str, sharded: bool, wl: Workload = Workload(), costs: Costs = Costs()) -> dict:
    """Run one configuration; returns its measured numbers."""
    rng = random.Random(wl.seed)
    clock = FakeClock(T0 - 3 * 3_600_000)
    svc = PhotoService(clock, Config(feed=FeedConfig(strategy=strategy, threshold=wl.celebrity_threshold),
                                     counter_sharding=sharded, nodes=tuple(f"db-{i}" for i in range(8)),
                                     cdn_capacity_bytes=48_000_000))
    users, celebs = build_network(svc, wl, rng)
    photos: list[str] = []
    prng = random.Random(wl.seed * 3 + 2)  # photos and processing times: the same in every configuration

    def new_photo(author: int, seq: int) -> tuple[bytes, bool]:
        if photos and prng.random() < wl.repost_prob:
            return sample_photo(prng.choice(photos)), True
        seed = f"photo-{author}-{seq}"
        photos.append(seed)
        return sample_photo(seed), False

    for i in range(wl.history_posts):  # three hours of history before the peak
        clock.set(T0 - 3 * 3_600_000 + i * (3 * 3_600_000 // wl.history_posts))
        author = prng.choice(users)
        post_photo(svc, author, new_photo(author, -i - 1)[0], "earlier")
        svc.process_pending()
    clock.set(T0)
    svc.aggregate_counters()
    base_writes = svc.feed.stats["fanout_writes"]
    base_pulls = svc.m_timelines.total()

    # -- arrivals (the same for every configuration: the RNG is reseeded below) --
    arng = random.Random(wl.seed * 7 + 1)
    end = wl.duration_s * 1000.0
    s0, s1 = wl.storm_at_s * 1000.0, (wl.storm_at_s + wl.storm_s) * 1000.0
    events: list[tuple[float, int, str, tuple]] = []
    seq = 0

    def push(t: float, kind: str, data: tuple = ()) -> None:
        nonlocal seq
        seq += 1
        heapq.heappush(events, (t, seq, kind, data))

    for t in _arrivals(wl.read_rate, 0, end, arng):
        push(t, "read", (arng.choice(users),))
    for t in _arrivals(wl.read_rate * (wl.storm_read_factor - 1), s0, s1, arng):
        push(t, "read", (arng.choice(users),))
    for u in users:  # the push notification about the celebrity post
        if svc.graph.follows(u, celebs[0]) and arng.random() < wl.notified_open_prob:
            t = s0 + arng.expovariate(1 / wl.notified_delay_ms)
            if t < end:
                push(t, "read", (u,))
    for t in _arrivals(wl.post_rate, 0, end, arng):
        push(t, "post", (arng.choice(users),))
    for t in _arrivals(wl.comment_rate, 0, end, arng):
        push(t, "comment", (arng.choice(users),))
    for i, c in enumerate(celebs):
        push(s0 + i * 5_000, "post", (c,))
    for t in range(5_000, int(end), 5_000):
        push(float(t), "aggregate")
    rng = random.Random(wl.seed * 13 + 5)

    db, rows = _Queues(), _Queues()
    media, fanout = _Pool(costs.media_workers), _Pool(costs.fanout_workers)
    read_ms, like_ms, post_ms, ready_ms, lag_ms, celeb_lag, comment_ms = ([] for _ in range(7))
    read_phase: dict[str, list[float]] = {"before": [], "storm": [], "after": []}
    errors = {"read": 0, "like": 0, "post": 0}
    posts_made = deduped = celeb_writes = likes_done = 0
    storm_post = None
    pulls_per_read: list[int] = []

    while events:
        t, _, kind, data = heapq.heappop(events)
        clock.set(T0 + int(t))
        if kind == "aggregate":
            svc.aggregate_counters()
        elif kind == "post":
            author = data[0]
            node = svc.shard_map.node_of(id_shard(author))
            api = costs.api_ms + costs.upload_put_ms + (db.run(node, t, costs.post_row_ms) - t)
            post_ms.append(api)
            errors["post"] += api > wl.deadline_ms
            data_bytes, dup = new_photo(author, int(t))
            done = media.run(t + api, costs.dedupe_ms if dup else costs.processing_ms * prng.uniform(0.7, 1.3))
            push(done, "ready", (author, data_bytes, t))
        elif kind == "ready":
            author, data_bytes, created = data
            before = svc.feed.stats["fanout_writes"]
            before_dedupe = svc.stats["media_deduped"]
            pid = post_photo(svc, author, data_bytes, "tonight")
            svc.process_pending()
            posts_made += 1
            deduped += svc.stats["media_deduped"] - before_dedupe
            ready_ms.append(t - created)
            writes = svc.feed.stats["fanout_writes"] - before
            if author in celebs:
                celeb_writes += writes
                if author == celebs[0]:
                    storm_post = pid
            finish = t
            for start in range(0, writes, costs.fanout_page):
                finish = max(finish, fanout.run(t, min(costs.fanout_page, writes - start) * costs.fanout_write_ms))
            lag_ms.append(finish - t)
            if author in celebs:
                celeb_lag.append(finish - t)
        elif kind == "read":
            viewer = data[0]
            page, st = svc.read_feed(viewer, 10)
            lat = costs.api_ms + (costs.cache_read_ms if st.cache_hit or st.cold_rebuild else 0.0)
            done = t + lat
            for a in st.pulled_authors if not st.cold_rebuild else []:
                done = max(done, db.run(svc.shard_map.node_of(id_shard(a)), t + lat, costs.timeline_query_ms,
                                        (s0, s1)))
            lat = (done - t) + st.candidates * costs.hydrate_ms + st.privacy_checks * costs.privacy_ms \
                + st.ranked * costs.rank_ms
            read_ms.append(lat)
            read_phase["before" if t < s0 else "storm" if t < s1 else "after"].append(lat)
            errors["read"] += lat > wl.deadline_ms
            pulls_per_read.append(st.timelines_pulled)
            for p in page["posts"][:3]:
                url = p["media"]["feed"]
                path, _, q = url.partition("?")
                params = dict(kv.split("=") for kv in q.split("&"))
                svc.media_get(path, int(params["expires"]), params["sig"], client=f"c{viewer % 50}")
            ids = [int(p["post_id"]) for p in page["posts"]]
            if storm_post in ids and rng.random() < wl.storm_like_prob:
                push(t + lat + rng.uniform(500, 3_000), "like", (viewer, storm_post))
            elif ids and rng.random() < wl.like_prob:
                push(t + lat + rng.uniform(500, 3_000), "like", (viewer, rng.choice(ids)))
        elif kind == "like":
            viewer, pid = data
            out = svc.like(viewer, pid)
            node = svc.shard_map.node_of(id_shard(pid))
            done = db.run(node, t + costs.api_ms, costs.like_row_ms)
            if out["result"] == "changed":
                likes_done += 1
                row = stable_hash(f"{pid}/{viewer}") % svc.counters.shard_count(pid)
                done = rows.run((pid, row), done, costs.counter_write_ms)
            like_ms.append(done - t)
            errors["like"] += done - t > wl.deadline_ms
        elif kind == "comment":
            viewer = data[0]
            page, _ = svc.read_feed(viewer, 3)
            if page["posts"]:
                svc.comment(viewer, int(page["posts"][0]["post_id"]), "nice")
                comment_ms.append(costs.api_ms + costs.comment_ms)

    storm_len = max(1.0, s1 - s0)
    db_util = {k: v / storm_len for k, v in sorted(db.work.items())}
    writes_total = svc.feed.stats["fanout_writes"] - base_writes
    n_reads = len(read_ms)
    return {
        "name": name, "strategy": strategy, "counters": "sharded" if sharded else "single row",
        "reads": n_reads, "read_ms": _lat(read_ms),
        "read_p99_by_phase_ms": {k: round(pct(v, 0.99), 2) for k, v in read_phase.items()},
        "read_errors": errors["read"], "read_error_rate": round(errors["read"] / max(1, n_reads), 4),
        "likes": len(like_ms), "likes_changed": likes_done, "like_ms": _lat(like_ms), "like_errors": errors["like"],
        "like_error_rate": round(errors["like"] / max(1, len(like_ms)), 4),
        "posts": posts_made, "post_api_ms": _lat(post_ms), "time_to_ready_ms": _lat(ready_ms),
        "media_deduped": deduped, "comments": len(comment_ms),
        "fanout_writes": writes_total, "write_amplification": round(writes_total / max(1, posts_made), 1),
        "celebrity_post_writes": celeb_writes, "fanout_lag_ms": _lat(lag_ms),
        "celebrity_fanout_lag_max_ms": round(max(celeb_lag, default=0.0), 2),
        "timelines_pulled_per_read": round(sum(pulls_per_read) / max(1, n_reads), 2),
        "timelines_pulled_total": int(svc.m_timelines.total() - base_pulls),
        "db_utilisation_storm_max": round(max(db_util.values(), default=0.0), 3),
        "cdn_hit_ratio": round(svc.cdn.hit_ratio(), 4), "cdn_origin_fetches": svc.cdn.origin_fetches,
        "feed_cache_entries": svc.cache.entries(), "feed_cache_bytes": svc.cache.memory_bytes(),
        "hot_posts": len(svc.counters.hot_posts),
        "storm_post_likes": svc.likes.count(storm_post) if storm_post else 0,
        "storm_post_counter_rows": svc.counters.shard_count(storm_post) if storm_post else 0,
        "throughput_per_s": round((n_reads + len(like_ms) + len(post_ms) + len(comment_ms)) / wl.duration_s, 1),
    }


def run_all(wl: Workload = Workload(), costs: Costs = Costs()) -> dict:
    """Every configuration on the same arrivals (golden ``load_simulation.json``)."""
    return {
        "workload": {"users": wl.users, "celebrities": [f"{s:.0%} of users" for s in wl.celebrity_shares],
                     "follows_per_user": f"{wl.follows_min} to {wl.follows_max}",
                     "history_posts": wl.history_posts, "duration_s": wl.duration_s,
                     "post_rate_per_s": wl.post_rate, "read_rate_per_s": wl.read_rate,
                     "storm": f"celebrity post at {wl.storm_at_s} s, {wl.storm_read_factor:g}x readers for "
                              f"{wl.storm_s} s, {wl.storm_like_prob:.0%} of them like it",
                     "celebrity_threshold": wl.celebrity_threshold, "deadline_ms": wl.deadline_ms},
        "costs": {k: getattr(costs, k) for k in costs.__dataclass_fields__},
        "runs": [run_config(n, s, sh, wl, costs) for n, s, sh in CONFIGS],
    }
