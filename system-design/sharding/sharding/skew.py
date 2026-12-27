"""Example 10: choosing a shard key, and what a celebrity tenant does to it.

A shard key decides two things at once: how evenly *load* spreads, and how
many shards a typical query must touch. This module replays one workload
(many tenants, one celebrity tenant with a quarter of all traffic) through
four shard-key choices on the same versioned map and reports, per choice:

* ``max_over_mean``: busiest shard / average shard (1.0 is perfect);
* ``hottest_share``: the busiest shard's share of all requests;
* ``shards_per_tenant_query``: how many shards "list this tenant's data" hits,
  and ``shards_per_celebrity_query``: the same for the celebrity;
* ``hot_split_helps``: whether splitting the hot shard spreads its load
  (:func:`~sharding.resharding.plan_hot_split`, or a range split for ``created_at``).

The pattern the numbers show (see the README table):

* ``tenant_id`` (hash tag) keeps a tenant on one shard (1-shard queries, local
  transactions) but the celebrity lands on a single slot: one shard takes
  the celebrity's 25% plus its fair share, and no split can help.
* ``tenant_id + user_id`` spreads perfectly but every tenant query fans out.
* salting only the celebrity (``tenant#0..15``) keeps 1-shard queries for
  everybody else and spreads the celebrity over 16 slots. The price: "list the
  celebrity's data" now asks every shard that holds one of those slots.
* a range key on ``created_at`` sends every new write to the last range.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import random
from collections import Counter

from sharding.range_sharding import RangeRouter
from sharding.resharding import plan_hot_split
from sharding.shard_map import ShardMap, slot_of

CELEBRITY = 0  # tenant id of the celebrity


def zipf_cdf(n: int, s: float) -> list[float]:
    """Cumulative Zipf(s) probabilities for ranks 1..n."""
    weights = [1 / (rank**s) for rank in range(1, n + 1)]
    total, running, out = sum(weights), 0.0, []
    for w in weights:
        running += w
        out.append(running / total)
    return out


def tenant_requests(requests: int, tenants: int = 1000, celebrity_share: float = 0.25,
                    zipf_s: float = 0.8, users: int = 1000, seed: int = 7) -> list[tuple[int, int]]:
    """``(tenant, user)`` pairs: the celebrity gets ``celebrity_share``, the rest Zipf(s)."""
    rng = random.Random(seed)
    cdf = zipf_cdf(tenants - 1, zipf_s)
    out = []
    for _ in range(requests):
        if rng.random() < celebrity_share:
            out.append((CELEBRITY, rng.randrange(users * 100)))
        else:
            out.append((1 + bisect.bisect_left(cdf, rng.random()), rng.randrange(users)))
    return out


def key_for(strategy: str, tenant: int, user: int, salt_buckets: int = 16) -> str:
    """The storage key a request uses under each shard-key ``strategy``."""
    if strategy == "tenant_id":
        return f"{{t{tenant}}}:u{user}"
    if strategy == "tenant_id+user_id":
        return f"t{tenant}:u{user}"
    if strategy == "tenant_id, celebrity salted":
        if tenant == CELEBRITY:
            return f"{{t{tenant}#{user % salt_buckets}}}:u{user}"
        return f"{{t{tenant}}}:u{user}"
    raise ValueError(strategy)


def _row(strategy: str, loads: Counter, num_shards: int, total: int, fanout: int, celebrity_fanout: int,
         split_helps: bool) -> dict[str, object]:
    counts = [loads.get(f"s{i}", 0) for i in range(num_shards)]
    mean = total / num_shards
    hottest = max(range(num_shards), key=lambda i: counts[i])
    return {"strategy": strategy, "max_over_mean": round(max(counts) / mean, 2),
            "hottest_shard": f"s{hottest}", "hottest_share": round(max(counts) / total, 4),
            "shards_per_tenant_query": fanout, "shards_per_celebrity_query": celebrity_fanout,
            "hot_split_helps": split_helps}


def _range_row(num_shards: int, requests: int) -> dict[str, object]:
    """Range sharding on a growing ``created_at``, replayed through a :class:`RangeRouter`.

    The shards were cut evenly over the rows that existed at time 0; every new
    row is later than all of them. Then the hot shard is split at its median
    and the same number of still newer rows arrives.
    """
    names = [f"s{i}" for i in range(num_shards)]
    history = 1_000  # rows per shard before the replay, at times below 0
    router = RangeRouter([-history * (num_shards - i) for i in range(1, num_shards)], names)
    loads = Counter(router.shard_for(t) for t in range(requests))
    hottest = max(loads, key=lambda s: loads[s])
    split = router.split(hottest, requests // 2, "new")
    after = Counter(split.shard_for(t) for t in range(requests, 2 * requests))
    # A tenant writes all the time, so its rows are in every range.
    return _row("created_at (range)", loads, num_shards, requests, num_shards, num_shards,
                split_helps=max(after.values()) < requests)


def shard_key_comparison(num_shards: int = 8, requests: int = 40_000, seed: int = 7) -> list[dict[str, object]]:
    """One row per shard-key choice for the same celebrity workload."""
    shard_map = ShardMap.even([f"s{i}" for i in range(num_shards)])
    workload = tenant_requests(requests, seed=seed)
    rows = []
    for strategy, fanout in (("tenant_id", 1), ("tenant_id+user_id", num_shards),
                             ("tenant_id, celebrity salted", 1)):
        loads: Counter = Counter()
        slot_load: Counter = Counter()
        celebrity_shards = set()
        for tenant, user in workload:
            key = key_for(strategy, tenant, user)
            loads[shard_map.shard_for(key)] += 1
            slot_load[slot_of(key)] += 1
            if tenant == CELEBRITY:
                celebrity_shards.add(shard_map.shard_for(key))
        hottest = max(loads, key=lambda s: (loads[s], s))
        split = plan_hot_split(shard_map, hottest, slot_load)
        rows.append(_row(strategy, loads, num_shards, requests, fanout, len(celebrity_shards), split.splittable))
    rows.append(_range_row(num_shards, requests))
    return rows


def format_table(rows: list[dict[str, object]]) -> str:
    """Markdown table for the README."""
    lines = ["| shard key | busiest / mean | busiest shard's share | shards per tenant query | hot split helps? |",
             "|---|---|---|---|---|"]
    for r in rows:
        fanout = str(r["shards_per_tenant_query"])
        if r["shards_per_celebrity_query"] != r["shards_per_tenant_query"]:
            fanout += f" (celebrity: {r['shards_per_celebrity_query']})"
        lines.append(f"| {r['strategy']} | {r['max_over_mean']:.2f} | {100 * r['hottest_share']:.1f}% | "
                     f"{fanout} | {'yes' if r['hot_split_helps'] else 'no'} |")
    return "\n".join(lines)


if __name__ == "__main__":  # pragma: no cover - manual report
    print(format_table(shard_key_comparison()))
