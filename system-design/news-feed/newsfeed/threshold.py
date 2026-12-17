"""Choosing the celebrity threshold from measured cost instead of a guess.

The hybrid's threshold T trades two kinds of work:

* every post by an author with F < T followers costs F + 1 timeline writes;
* every feed read costs one author-timeline read per followed author with
  F >= T who has posted (the pulled authors), on the latency-critical path.

Raising T moves work from reads to writes. Where the minimum lies depends on
the follower distribution, who posts how often and who reads how often,
so it is *measured*: :func:`threshold_costs` replays a real event stream
over the real follow graph and counts, for each candidate threshold, exactly
the writes and timeline reads that :class:`~newsfeed.hybrid.HybridFeed`
would do (a unit test checks the counts against the hybrid itself). The
counts are turned into server time with :class:`UnitCosts` and
:func:`choose_threshold` takes the cheapest.

The unit costs are inputs, not constants of nature: measure them on your
cache and post store (the defaults are the ones the load test's latency
model uses). Two guard rails a real deployment adds on top of the minimum:
a cap on pulled timelines per read (each one is a fan-in call on the read
path, so p99 grows with them) and a cap on fan-out per post (one post should
not occupy a worker for seconds).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable
from dataclasses import asdict, dataclass

from newsfeed.model import FollowGraph


@dataclass(frozen=True)
class UnitCosts:
    """Server time per unit of work, in microseconds."""

    write_us: float = 20.0  # one post ID written into one timeline (pipelined)
    timeline_read_us: float = 250.0  # one author timeline read from the post store at feed time

    def as_dict(self) -> dict:
        """JSON-friendly form."""
        return asdict(self)


def threshold_costs(
    graph: FollowGraph,
    stream: Iterable[tuple[str, str]],
    thresholds: Iterable[int],
    costs: UnitCosts = UnitCosts(),
    duration_s: float | None = None,
) -> list[dict]:
    """Writes, timeline reads and cost for each threshold over ``stream``.

    ``stream`` holds ``("post", author)`` and ``("read", user)`` events in
    time order; the graph is taken as fixed during the stream. With
    ``duration_s`` the cost is also given as server-seconds per second
    (that is, how many cores the work keeps busy).
    """
    events = [e for e in stream if e[0] in ("post", "read")]
    thresholds = sorted(set(thresholds))
    follower_count: dict[str, int] = {}

    def followers(user: str) -> int:
        n = follower_count.get(user)
        if n is None:
            n = follower_count[user] = graph.follower_count(user)
        return n

    rows = []
    for t in thresholds:
        writes = reads = 0
        pulled: set[str] = set()
        for kind, user in events:
            if kind == "post":
                f = followers(user)
                if f >= t:
                    pulled.add(user)
                else:
                    writes += f + 1
            elif pulled:
                following = graph.following(user)
                if len(pulled) < len(following):
                    n = sum(1 for a in pulled if a == user or graph.is_following(user, a))
                else:
                    n = (user in pulled) + sum(1 for a in following if a in pulled)
                reads += n
        write_ms = writes * costs.write_us / 1000
        read_ms = reads * costs.timeline_read_us / 1000
        row = {"threshold": t, "feed_writes": writes, "timeline_reads": reads,
               "write_cost_ms": round(write_ms, 1), "read_cost_ms": round(read_ms, 1),
               "total_cost_ms": round(write_ms + read_ms, 1)}
        if duration_s:
            row["cores"] = round((write_ms + read_ms) / 1000 / duration_s, 3)
        rows.append(row)
    return rows


def choose_threshold(rows: list[dict]) -> int:
    """The threshold with the lowest total cost (ties: the higher one, fewer reads on the hot path)."""
    best = min(rows, key=lambda r: (r["total_cost_ms"], -r["threshold"]))
    return best["threshold"]
