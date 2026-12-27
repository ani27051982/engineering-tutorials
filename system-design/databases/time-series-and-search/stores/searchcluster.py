"""A sharded, replicated search index: routing, scatter-gather top k, distributed scoring, failures.

An index is split into a fixed number of **primary shards**; each document
lives on exactly one, chosen by ``hash(routing) % shards`` where the routing
value is the document id unless the caller gives one (a tenant id, say).
Each primary has ``replicas`` copies that receive every write *after* the
primary applied it. Every copy refreshes on its own timer, so copies of the
same shard can expose different documents for up to a refresh interval.

A search is **scatter-gather**: the coordinator sends the query to one copy
of every shard, each returns its own top ``k`` (ids and scores), the
coordinator merges them into the global top ``k`` and fetches the sources.
Asking every shard for ``k`` is enough, because the global top ``k`` is a
subset of the union of the per-shard top ``k`` lists.

**The distributed scoring problem.** BM25 uses collection statistics (number
of documents, document frequency of each term, average length). With
``query_then_fetch`` each shard scores with its *own* statistics. When a term
is common on one shard and rare on another (routing by tenant does that, and
so do small indexes and deleted documents), the same document would get
another score on another shard, and the merged ranking is not the ranking a
single index would give. ``dfs_query_then_fetch`` first asks every shard for
its statistics of the query terms, sums them, and sends the *global*
statistics with the query: one extra round trip for exact scores.

**Failures.** A shard copy may be down (the request fails fast) or slow (the
request times out after ``shard_timeout_ms``). The coordinator retries the
next copy of that shard after a jittered exponential backoff. If every copy
fails, the response is **partial**: it says how many shards failed instead
of failing the whole search (``allow_partial_results=False`` turns that into
an error). A replica that misses a write is taken out of the in-sync set
(searches skip it) until it is recovered from the primary.

**Hot shards.** Routing by tenant keeps a tenant's documents on one shard
(cheap searches for that tenant), but a big tenant makes a big shard.
``routing_partition_size`` spreads each routing value over that many shards:
``shard = (hash(routing) + hash(id) % p) % shards``.

**Growing.** The shard count is fixed because ``hash % shards`` moves almost
every document when it changes. :meth:`SearchCluster.split` doubles it:
a document of shard ``s`` lands on ``s`` or ``s + shards``, so each new shard
is filled from exactly one old shard (Elasticsearch's ``_split``).

Latency is modelled from the work each shard does (segments visited,
postings scanned) plus injected slowness, garbage-collection pauses and
network round trips, so the simulation is deterministic.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
from dataclasses import dataclass, field

from stores.analysis import analyze
from stores.hashing import stable_hash
from stores.segments import ShardIndex, TermStats

MODES = ("query_then_fetch", "dfs_query_then_fetch")


@dataclass(frozen=True)
class LatencyModel:
    """Milliseconds charged per unit of work, and injected noise (deterministic with a seed)."""

    rtt_ms: float = 0.2
    shard_base_ms: float = 0.3
    per_segment_ms: float = 0.05
    per_posting_ms: float = 0.0004
    stats_base_ms: float = 0.15
    merge_per_hit_ms: float = 0.002
    gc_pause_prob: float = 0.004
    gc_pause_ms: float = 60.0
    down_fail_ms: float = 1.0
    backoff_base_ms: float = 5.0


@dataclass
class SearchResult:
    """What a search returns: hits plus how the scatter-gather went."""

    hits: list[dict]
    total: int
    shards_total: int
    shards_ok: int
    shards_failed: int
    retries: int
    timed_out: int
    took_ms: float
    fanout: int
    postings: int
    segments: int
    mode: str

    def view(self) -> dict:
        return {
            "hits": self.hits, "total": self.total, "took_ms": round(self.took_ms, 3), "mode": self.mode,
            "_shards": {"total": self.shards_total, "successful": self.shards_ok, "failed": self.shards_failed,
                        "retries": self.retries, "timed_out": self.timed_out},
            "cost": {"shard_requests": self.fanout, "postings": self.postings, "segments": self.segments},
        }


class PartialResultsError(Exception):
    """Some shards failed and the caller did not allow partial results."""


class ShardUnavailableError(Exception):
    """No copy of the document's shard is up, so nobody can say whether the document exists."""


@dataclass
class ClusterStats:
    searches: int = 0
    shard_requests: int = 0
    shard_failures: int = 0
    shard_timeouts: int = 0
    retries: int = 0
    partial: int = 0
    replica_drops: int = 0
    recoveries: int = 0


class SearchCluster:
    """``shards`` primaries with ``replicas`` copies each, behind one coordinator."""

    def __init__(self, clock, shards: int = 4, replicas: int = 1, refresh_interval_ms: float | None = 1_000,
                 routing_partition_size: int = 1, merge_factor: int = 10, shard_timeout_ms: float = 100.0,
                 max_retries: int = 2, seed: int = 7, latency: LatencyModel = LatencyModel(),
                 translog_durability: str = "request") -> None:
        """Copy ``j`` of every shard refreshes ``j / (replicas + 1)`` of an interval after the primary."""
        if routing_partition_size < 1 or routing_partition_size > shards:
            raise ValueError("routing_partition_size must be between 1 and the shard count")
        self.clock = clock
        self.n = shards
        self.replicas = replicas
        self.refresh_interval_ms = refresh_interval_ms
        self.routing_partition_size = routing_partition_size
        self.merge_factor = merge_factor
        self.shard_timeout_ms = shard_timeout_ms
        self.max_retries = max_retries
        self.latency = latency
        self.rng = random.Random(seed)
        self.translog_durability = translog_durability
        self.copies: list[list[ShardIndex]] = []
        for s in range(shards):
            row = []
            for j in range(replicas + 1):
                offset = (refresh_interval_ms or 0) * j / (replicas + 1)
                row.append(ShardIndex(f"s{s}{'p' if j == 0 else f'r{j}'}", clock, refresh_interval_ms, offset,
                                      merge_factor, translog_durability))
            self.copies.append(row)
        self.in_sync: list[set[int]] = [set(range(replicas + 1)) for _ in range(shards)]
        self.stats = ClusterStats()
        self._rr = 0

    # ---------------------------------------------------------------- routing
    def route(self, doc_id: str, routing: str | None = None) -> int:
        """The shard of a document."""
        if routing is None:
            return stable_hash(doc_id) % self.n
        p = self.routing_partition_size
        return (stable_hash(routing) + (stable_hash(doc_id) % p if p > 1 else 0)) % self.n

    def shards_for(self, routing: str | None = None) -> list[int]:
        """The shards a search must ask: all of them, or only those that may hold documents of ``routing``."""
        if routing is None:
            return list(range(self.n))
        return sorted({(stable_hash(routing) + i) % self.n for i in range(self.routing_partition_size)})

    # ----------------------------------------------------------------- writes
    def index(self, doc_id: str, source: dict, routing: str | None = None, version: int | None = None,
              version_type: str = "internal", refresh: str | None = None, if_version: int | None = None) -> dict:
        """Index on the primary, then on every in-sync replica. ``refresh``: ``None``, ``"true"`` or ``"wait_for"``."""
        s = self.route(doc_id, routing)
        if routing is not None:
            source = {**source, "_routing": routing}
        primary = self.copies[s][0]
        if primary.down:
            return {"result": "unavailable", "shard": s, "_id": doc_id}
        result, v = primary.index(doc_id, source, version, version_type, if_version)
        replicated = 0
        if result in ("created", "updated"):
            for j in sorted(self.in_sync[s] - {0}):
                copy = self.copies[s][j]
                if copy.down:
                    self.in_sync[s].discard(j)  # it missed a write: no longer in sync
                    self.stats.replica_drops += 1
                    continue
                copy.index(doc_id, source, v, "external")
                replicated += 1
        out = {"result": result, "_id": doc_id, "_version": v, "shard": s, "replicated": replicated}
        return self._after_write(out, refresh)

    def delete(self, doc_id: str, routing: str | None = None, refresh: str | None = None) -> dict:
        s = self.route(doc_id, routing)
        primary = self.copies[s][0]
        if primary.down:
            return {"result": "unavailable", "shard": s, "_id": doc_id}
        result, v = primary.delete(doc_id)
        if result == "deleted":
            for j in sorted(self.in_sync[s] - {0}):
                copy = self.copies[s][j]
                if copy.down:
                    self.in_sync[s].discard(j)
                    self.stats.replica_drops += 1
                    continue
                copy.delete(doc_id)
        return self._after_write({"result": result, "_id": doc_id, "_version": v, "shard": s}, refresh)

    def _searchable_at(self, s: int, doc_id: str) -> float:
        """When every in-sync copy shows the document as it is now: at once, or at the latest next refresh."""
        waiting = [copy.next_refresh for copy in (self.copies[s][j] for j in self.in_sync[s])
                   if not copy.is_searchable(doc_id)]
        return max(waiting, default=self.clock.now_ms())

    def _after_write(self, out: dict, refresh: str | None) -> dict:
        s = out["shard"]
        if refresh == "true":
            for j in self.in_sync[s]:
                self.copies[s][j].refresh()
        out["searchable_at_ms"] = until = self._searchable_at(s, out["_id"])
        if refresh == "wait_for":
            if until != float("inf"):
                self.clock.sleep(until - self.clock.now_ms())
            self.tick()
        return out

    def get(self, doc_id: str, routing: str | None = None) -> dict | None:
        """Real-time get from the version map of the primary, or of an in-sync replica while the primary is down."""
        s = self.route(doc_id, routing)
        up = [self.copies[s][j] for j in sorted(self.in_sync[s]) if not self.copies[s][j].down]
        if not up:
            raise ShardUnavailableError(f"no copy of shard {s} is up")
        hit = up[0].get(doc_id)
        if hit is None:
            return None
        return {"_id": doc_id, "_version": hit[0], "_source": hit[1], "shard": s}

    def tick(self) -> int:
        """Run due refreshes on every copy; returns how many ran."""
        return sum(copy.tick() for row in self.copies for copy in row if not copy.down)

    def refresh(self) -> None:
        for row in self.copies:
            for copy in row:
                if not copy.down:
                    copy.refresh()

    def flush(self) -> None:
        for row in self.copies:
            for copy in row:
                if not copy.down:
                    copy.flush()

    # -------------------------------------------------------------- failures
    def set_down(self, shard: int, copy: int, down: bool = True) -> None:
        self.copies[shard][copy].down = down

    def set_slow(self, shard: int, copy: int, extra_ms: float) -> None:
        self.copies[shard][copy].slow_ms = extra_ms

    def recover_replica(self, shard: int, copy: int) -> int:
        """Bring a replica back in sync by copying the primary's segments and version map (peer recovery)."""
        primary, rep = self.copies[shard][0], self.copies[shard][copy]
        primary.refresh()
        rep.down = False
        rep.live = dict(primary.live)
        rep.buffer, rep.pending_deletes = [], set()
        rep.segments = []
        rep.loc = {}
        from stores.segments import Segment  # local import keeps the module graph simple

        for seg in primary.segments:
            docs = seg.live_docs()
            if docs:
                rep._seg_no += 1
                copy_seg = Segment(f"{rep.name}_{rep._seg_no}", docs)
                rep.segments.append(copy_seg)
                for i, doc_id in enumerate(copy_seg.ids):
                    rep.loc[doc_id] = (copy_seg, i)
        rep.seq = primary.seq
        rep._commit()  # its own old translog and commit describe a copy that no longer exists
        self.in_sync[shard].add(copy)
        self.stats.recoveries += 1
        return sum(s.doc_count for s in rep.segments)

    # ------------------------------------------------------------------ reads
    def _order(self, shard: int, preference: str | None) -> list[int]:
        """Copies of a shard in the order the coordinator tries them."""
        copies = sorted(self.in_sync[shard])
        if preference is not None:
            start = stable_hash(f"{preference}:{shard}") % len(copies)
        else:
            start = self._rr % len(copies)
        return copies[start:] + copies[:start]

    def _shard_cost(self, copy: ShardIndex, segments: int, postings: int) -> float:
        lm = self.latency
        ms = lm.rtt_ms + lm.shard_base_ms + lm.per_segment_ms * segments + lm.per_posting_ms * postings + copy.slow_ms
        if lm.gc_pause_prob and self.rng.random() < lm.gc_pause_prob:
            ms += lm.gc_pause_ms
        return ms

    def search(self, query: str, k: int = 10, mode: str = "query_then_fetch", preference: str | None = None,
               operator: str = "or", allow_partial_results: bool = True, routing: str | None = None) -> SearchResult:
        """Scatter the query to one copy of every shard, gather each top k, merge, fetch.

        ``routing`` asks only the shards that hold that routing key. It narrows *where* to look, not what
        matches: documents of other keys on the same shards are found too (as in Elasticsearch).
        """
        if mode not in MODES:
            raise ValueError(f"mode must be one of {MODES}")
        terms = analyze(query)
        lm = self.latency
        self.stats.searches += 1
        self._rr += 1
        plan = {s: self._order(s, preference)[: self.max_retries + 1] for s in self.shards_for(routing)}
        took = 0.0
        stats = None
        fanout = retries = timeouts = 0

        def backoff(attempt: int) -> float:
            nonlocal retries
            retries += 1
            self.stats.retries += 1
            return lm.backoff_base_ms * (2 ** (attempt - 1)) * (0.5 + self.rng.random())

        def failed_after(copy: ShardIndex, cost: float) -> float | None:
            """Time lost on a copy that is down or slower than the timeout; ``None`` when it answers."""
            nonlocal timeouts
            if copy.down:
                self.stats.shard_failures += 1
                return lm.down_fail_ms
            if cost > self.shard_timeout_ms:
                timeouts += 1
                self.stats.shard_timeouts += 1
                return self.shard_timeout_ms
            return None

        if mode == "dfs_query_then_fetch" and terms:
            stats = TermStats()
            phase = 0.0
            for s in plan:  # a shard that cannot answer here leaves its statistics out; the query round reports it
                elapsed = 0.0
                for attempt, j in enumerate(plan[s]):
                    if attempt:
                        elapsed += backoff(attempt)
                    copy = self.copies[s][j]
                    fanout += 1
                    self.stats.shard_requests += 1
                    cost = lm.rtt_ms + lm.stats_base_ms + lm.per_segment_ms * len(copy.segments) + copy.slow_ms
                    lost = failed_after(copy, cost)
                    if lost is not None:
                        elapsed += lost
                        continue
                    stats.add(copy.term_stats(terms))
                    elapsed += cost
                    break
                phase = max(phase, elapsed)
            took += phase
        gathered: list[tuple[float, str, dict, int]] = []
        total = ok = failed = postings = segments = 0
        slowest = 0.0
        for s in plan:
            elapsed = 0.0
            answered = False
            for attempt, j in enumerate(plan[s]):
                if attempt:
                    elapsed += backoff(attempt)
                copy = self.copies[s][j]
                fanout += 1
                self.stats.shard_requests += 1
                res = copy.search(terms, k, stats, operator) if terms and not copy.down else None
                cost = 0.0 if copy.down else self._shard_cost(copy, res.segments if res else 0,
                                                              res.postings if res else 0)
                lost = failed_after(copy, cost)
                if lost is not None:
                    elapsed += lost
                    continue
                elapsed += cost
                answered = True
                if res:
                    total += res.total
                    postings += res.postings
                    segments += res.segments
                    gathered.extend((score, doc_id, src, s) for score, doc_id, src in res.top)
                break
            slowest = max(slowest, elapsed)
            if answered:
                ok += 1
            else:
                failed += 1
        if failed:
            self.stats.partial += 1
            if not allow_partial_results:
                raise PartialResultsError(f"{failed} of {len(plan)} shards failed")
        gathered.sort(key=lambda x: (-x[0], x[1]))
        top = gathered[:k]
        took += slowest + lm.merge_per_hit_ms * len(gathered) + (lm.rtt_ms if top else 0.0)  # merge, then fetch
        hits = [{"_id": doc_id, "_score": round(score, 6), "shard": s, "title": src.get("title", "")}
                for score, doc_id, src, s in top]
        return SearchResult(hits, total, len(plan), ok, failed, retries, timeouts, took, fanout, postings, segments,
                            mode)

    # ------------------------------------------------------------- resharding
    def split(self) -> "SearchCluster":
        """A new cluster with twice the shards; each old shard's documents go to ``s`` or ``s + n`` only."""
        new = SearchCluster(self.clock, self.n * 2, self.replicas, self.refresh_interval_ms,
                            self.routing_partition_size, self.merge_factor, self.shard_timeout_ms, self.max_retries,
                            seed=self.rng.randrange(1 << 30), latency=self.latency,
                            translog_durability=self.translog_durability)
        for s, row in enumerate(self.copies):
            primary = row[0]
            for doc_id, (version, source) in sorted(primary.live.items()):
                if source is None:
                    continue
                routing = source.get("_routing")
                target = new.route(doc_id, routing)
                if target not in (s, s + self.n):
                    raise AssertionError(f"split moved {doc_id} from shard {s} to {target}")
                new.index(doc_id, source, routing, version, "external")
        new.refresh()
        return new

    # ---------------------------------------------------------------- sizing
    def docs_per_shard(self) -> list[int]:
        return [sum(1 for v in row[0].live.values() if v[1] is not None) for row in self.copies]

    def segments_per_shard(self) -> list[int]:
        return [len(row[0].segments) for row in self.copies]
