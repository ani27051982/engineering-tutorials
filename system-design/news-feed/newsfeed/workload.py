"""A seeded social-network workload for comparing push, pull and hybrid.

The same events (follows, then posts and feed reads interleaved) are replayed
against each strategy, and the work counters are compared. The graph has a few
*celebrities* followed by most users and many regular users followed by a
handful of others, which is the skew that makes the choice interesting.

Run ``python3 -m newsfeed.workload`` to print the comparison table.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
import random
from dataclasses import asdict, dataclass

from newsfeed.clock import FakeClock, SequentialIds
from newsfeed.fanout_read import PullFeed
from newsfeed.fanout_write import PushFeed
from newsfeed.hybrid import HybridFeed
from newsfeed.model import FollowGraph, PostStore
from newsfeed.scaled import ScaledFeed
from newsfeed.strategy import FeedStrategy


@dataclass(frozen=True)
class Workload:
    """Shape of the simulated network. Every count is exact for a given seed."""

    users: int = 400
    celebrities: int = 4
    celebrity_follow_percent: int = 60  # chance (in %) that a user follows each celebrity
    regular_follows: int = 8  # regular accounts each user follows
    posts: int = 800
    celebrity_post_percent: int = 20  # share of posts written by celebrities
    reads: int = 1_200
    feed_limit: int = 20
    seed: int = 7

    def as_dict(self) -> dict:
        """JSON-friendly form."""
        return asdict(self)


def user_name(i: int, w: Workload) -> str:
    """``celeb0..`` for the first ``celebrities`` users, ``user<i>`` for the rest."""
    return f"celeb{i}" if i < w.celebrities else f"user{i}"


def events(w: Workload) -> list[tuple[str, ...]]:
    """The event list: ``("follow", a, b)``, then ``("post", author)`` and ``("read", user)``."""
    rng = random.Random(w.seed)
    names = [user_name(i, w) for i in range(w.users)]
    celebs, regular = names[: w.celebrities], names[w.celebrities :]
    out: list[tuple[str, ...]] = []
    for user in names:
        for celeb in celebs:
            if celeb != user and rng.randrange(100) < w.celebrity_follow_percent:
                out.append(("follow", user, celeb))
        # Sample one spare so that skipping the user themselves still leaves enough.
        picks = [f for f in rng.sample(regular, w.regular_follows + 1) if f != user]
        out.extend(("follow", user, f) for f in picks[: w.regular_follows])
    timeline: list[tuple[str, ...]] = []
    posts_left, reads_left = w.posts, w.reads
    while posts_left or reads_left:
        # Interleave so reads see a feed that is still growing.
        if posts_left and (not reads_left or rng.randrange(posts_left + reads_left) < posts_left):
            pool = celebs if rng.randrange(100) < w.celebrity_post_percent else regular
            timeline.append(("post", rng.choice(pool)))
            posts_left -= 1
        else:
            timeline.append(("read", rng.choice(names)))
            reads_left -= 1
    return out + timeline


def make_strategy(name: str, store: PostStore, graph: FollowGraph, threshold: int | None = None) -> FeedStrategy:
    """Build ``push``, ``pull``, ``hybrid`` or ``scaled`` (with ``threshold``) over a shared store and graph.

    ``scaled`` is the hybrid with a sharded timeline cache and an async fan-out
    queue (:mod:`newsfeed.scaled`); :func:`run` drains its queue before every read.
    """
    if name == "push":
        return PushFeed(store, graph, cache_size=10_000)
    if name == "pull":
        return PullFeed(store, graph)
    if name == "hybrid":
        return HybridFeed(store, graph, celebrity_threshold=threshold or 1_000, cache_size=10_000)
    if name == "scaled":
        return ScaledFeed(store, graph, celebrity_threshold=threshold or 1_000, max_len=10_000, batch_size=50)
    raise ValueError(f"unknown strategy {name!r}")


def run(name: str, w: Workload = Workload(), threshold: int | None = None) -> dict:
    """Replay the workload against one strategy; return its work and a digest of every feed read.

    Equal digests mean the strategies showed users exactly the same feeds.
    The caches are made large enough never to evict, so that holds exactly.
    """
    clock = FakeClock(1_700_000_000_000)
    store, graph = PostStore(clock, SequentialIds()), FollowGraph()
    strategy = make_strategy(name, store, graph, threshold)
    digest = hashlib.sha256()
    for event in events(w):
        if event[0] == "follow":
            if graph.follow(event[1], event[2]):
                strategy.on_follow(event[1], event[2])
        elif event[0] == "post":
            clock.advance(1_000)
            strategy.on_publish(store.publish(event[1], f"post by {event[1]}"))
        else:
            if isinstance(strategy, ScaledFeed):
                strategy.drain()  # let the fan-out catch up: the read is after the window
            feed = strategy.read(event[1], w.feed_limit)
            digest.update((",".join(str(p.post_id) for p in feed) + ";").encode())
    counters = strategy.counters.as_dict()
    return {
        **counters,
        "work_per_post": round(counters["feed_writes"] / w.posts, 2),
        "timelines_per_read": round(counters["timeline_reads"] / w.reads, 2),
        "feeds_digest": digest.hexdigest()[:16],
    }


def graph_summary(w: Workload = Workload()) -> dict:
    """Follower counts of the celebrities and the average of everyone else."""
    graph = FollowGraph()
    for event in events(w):
        if event[0] == "follow":
            graph.follow(event[1], event[2])
    regular = [user_name(i, w) for i in range(w.celebrities, w.users)]
    return {
        "edges": sum(graph.follower_count(u) for u in graph.users()),
        "celebrity_followers": {user_name(i, w): graph.follower_count(user_name(i, w)) for i in range(w.celebrities)},
        "max_regular_followers": max(graph.follower_count(u) for u in regular),
        "mean_regular_followers_x100": sum(graph.follower_count(u) for u in regular) * 100 // len(regular),
    }


def comparison(w: Workload = Workload(), threshold: int = 100) -> dict:
    """Push, pull and hybrid on the same workload."""
    return {
        "workload": w.as_dict(),
        "graph": graph_summary(w),
        "celebrity_posts": sum(1 for e in events(w) if e[0] == "post"
                               and e[1] in {user_name(i, w) for i in range(w.celebrities)}),
        "hybrid_threshold": threshold,
        "strategies": {
            "push": run("push", w),
            "pull": run("pull", w),
            "hybrid": run("hybrid", w, threshold),
        },
    }


def threshold_sweep(w: Workload = Workload(), thresholds: tuple[int, ...] = (1, 20, 100, 1_000)) -> list[dict]:
    """Hybrid work as the celebrity threshold moves from "pull everyone" to "push everyone"."""
    return [{"threshold": t, **run("hybrid", w, t)} for t in thresholds]


if __name__ == "__main__":  # pragma: no cover - manual report
    result = comparison()
    print(f"{'strategy':<8} {'feed writes':>12} {'cache reads':>12} {'timeline reads':>15} {'posts scanned':>14}")
    for name, row in result["strategies"].items():
        print(f"{name:<8} {row['feed_writes']:>12} {row['cache_reads']:>12} "
              f"{row['timeline_reads']:>15} {row['posts_scanned']:>14}")
