"""Sharding a time-series store: by series hash, by metric name, or by time.

One TSDB node holds a few million active series; beyond that the head does
not fit in memory and one node cannot take every write. There are three
common ways to split the data, and each moves the cost somewhere else:

* **by series hash** (Cortex, Mimir, VictoriaMetrics' ``vminsert``): the hash
  of the full label set picks the shard with jump consistent hashing. Writes
  spread evenly, even when one metric explodes, but a query for one metric
  must ask every shard (fan-out = number of shards).
* **by metric name**: all series of a metric on one shard. A query for one
  metric asks one shard, but one big or exploding metric makes one hot
  shard (and one shard's memory limit caps a metric).
* **by time** (classic time-partitioned tables, or "the newest shard takes
  every write"): each time window is one shard. A query over the last hour
  asks one shard, but every write of the moment goes to the same shard, and
  old shards sit idle.

:class:`ShardedTSDB` implements all three over real :class:`~stores.tsdb.TSDB`
instances, counts the appends each shard takes and the shards each query
asks, and :func:`moved_fraction` measures what adding a shard moves.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from stores.hashing import jump_hash, stable_hash
from stores.tsdb import BLOCK_MS, TSDB, Labels, Matcher, QueryCost, QueryLimitError, metric_name, series_key

STRATEGIES = ("series", "metric", "time")


class ShardedTSDB:
    """``n`` TSDB shards behind one router, with the routing strategy as a parameter."""

    def __init__(self, shards: int, strategy: str = "series", time_span_ms: int = BLOCK_MS,
                 max_series_per_metric: int | None = None, **tsdb_kw) -> None:
        """``max_series_per_metric`` is a *global* limit, split evenly over the shards that can hold the metric."""
        if strategy not in STRATEGIES:
            raise ValueError(f"strategy must be one of {STRATEGIES}")
        self.n = shards
        self.strategy = strategy
        self.time_span_ms = time_span_ms
        per_shard = None
        if max_series_per_metric is not None:
            per_shard = max_series_per_metric if strategy == "metric" else -(-max_series_per_metric // shards)
        self.shards = [TSDB(max_series_per_metric=per_shard, **tsdb_kw) for _ in range(shards)]
        self.appends = [0] * shards
        self.query_fanout = 0
        self.queries = 0
        self.last_shard_costs: list[QueryCost] = []
        # Label set -> shard, for series in a head only (hashing every sample is wasted work, but a
        # route remembered for a refused or collected series would be memory that nothing ever frees).
        self._routes: dict[Labels, int] = {}

    def shard_for(self, labels: Labels, t: int) -> int:
        """Which shard stores this sample."""
        if self.strategy == "time":
            return (t // self.time_span_ms) % self.n
        shard = self._routes.get(labels)
        if shard is None:
            key = series_key(labels) if self.strategy == "series" else metric_name(labels)
            shard = jump_hash(stable_hash(key), self.n)
        return shard

    def append(self, labels: Labels, t: int, v: float) -> str:
        i = self.shard_for(labels, t)
        self.appends[i] += 1
        result = self.shards[i].append(labels, t, v)
        if self.strategy != "time" and labels not in self._routes and labels in self.shards[i].by_labels:
            self._routes[labels] = i
        return result

    def compact(self, now: int | None = None) -> int:
        """Cut what is due on every shard (``now``: see :meth:`TSDB.compact`)."""
        before = sum(s.stats.series_removed for s in self.shards)
        cut = sum(len(s.compact(now)) for s in self.shards)
        if sum(s.stats.series_removed for s in self.shards) != before:
            self._routes = {lb: i for lb, i in self._routes.items() if lb in self.shards[i].by_labels}
        return cut

    def shards_for_query(self, matchers: list[Matcher], start: int, end: int) -> list[int]:
        """The shards a select must ask."""
        if self.strategy == "metric":
            names = [m.value for m in matchers if m.name == "__name__" and m.op == "="]
            if names:
                return [jump_hash(stable_hash(names[0]), self.n)]
            return list(range(self.n))
        if self.strategy == "time":
            first, last = start // self.time_span_ms, end // self.time_span_ms
            if last - first + 1 >= self.n:
                return list(range(self.n))
            return sorted({w % self.n for w in range(first, last + 1)})
        return list(range(self.n))

    def select(self, matchers: list[Matcher], start: int, end: int):
        """Scatter the select to the shards that may hold data, gather and merge per series."""
        cost = QueryCost()
        merged: dict[Labels, list] = {}
        asked = self.shards_for_query(matchers, start, end)
        limit = self.shards[0].max_query_series
        # Check the limit on the index first (heads and blocks), before any chunk is decoded on any shard.
        matched = len(set().union(*(self.shards[i].matching_labels(matchers, start, end) for i in asked)))
        if matched > limit:
            raise QueryLimitError(f"query selects {matched:,} series, limit {limit:,}")
        self.queries += 1
        self.query_fanout += len(asked)
        self.last_shard_costs = []
        for i in asked:
            left = self.shards[i].max_query_samples - cost.samples  # the sample limit is for the whole query
            series, c = self.shards[i].select(matchers, start, end, left)
            self.last_shard_costs.append(c)
            cost.add(c)
            for labels, samples in series:
                merged.setdefault(labels, []).extend(samples)
        out = []
        for labels in sorted(merged):
            samples = sorted(set(merged[labels]))
            out.append((labels, samples))
        cost.series = len(out)
        return out, cost

    @property
    def active_series(self) -> int:
        return sum(s.active_series for s in self.shards)

    def series_per_shard(self) -> list[int]:
        return [s.active_series for s in self.shards]


def imbalance(loads: list[float]) -> float:
    """max / mean (1.0 is perfectly even)."""
    mean = sum(loads) / len(loads) if loads else 0.0
    return max(loads) / mean if mean else 0.0


def moved_fraction(keys: list[str], old_n: int, new_n: int, method: str = "jump") -> float:
    """Share of keys whose shard changes when going from ``old_n`` to ``new_n`` shards."""
    moved = 0
    for k in keys:
        h = stable_hash(k)
        if method == "jump":
            a, b = jump_hash(h, old_n), jump_hash(h, new_n)
        else:
            a, b = h % old_n, h % new_n
        moved += a != b
    return moved / len(keys) if keys else 0.0
