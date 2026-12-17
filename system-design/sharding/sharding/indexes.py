"""Example 8: cross-shard reads: scatter-gather, local and global secondary indexes.

The shard key answers "where is user 42?" in one hop. Any other question
("who has email ada@example.com?", "all users in Pune") has two answers:

**Scatter-gather over local indexes.** Every shard indexes its own rows
(:attr:`ShardNode.local_index`), updated in the same local write as the row,
so the index is never stale. A query must ask *every* shard and wait for the
slowest. :func:`scatter_gather` gives each shard a timeout and returns a
*partial* result that names the shards that timed out or failed, rather than
hanging on one slow shard or failing the whole query. The caller decides
whether partial is acceptable (a search page: yes; a balance: no).

**A global index partitioned by the indexed term.** The entry for
``email = ada@example.com`` lives on one index partition, chosen by hashing the
term, so a lookup is one hop plus one base-row read, however many shards there
are. But the row and its index entry are on *different* shards, so keeping
them in step synchronously would need a distributed transaction (two-phase
commit) on every write: slower writes, and a write fails whenever either shard
is down. Instead each shard emits change events (an outbox / CDC stream) and
:class:`GlobalIndexer` applies them **asynchronously**. Reads can therefore be
stale (a new email is not found yet, an old one still is) until the indexer
catches up, which is the trade DynamoDB makes for global secondary indexes.

Events may arrive twice or out of order (retries, several partitions). Each
carries the row's version and the index keeps the highest version it has
applied per row, so duplicates and late, older events are ignored.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections.abc import Callable, Iterable, Mapping
from dataclasses import dataclass, field
from typing import Any

from sharding.metrics import Registry, log_event
from sharding.node import ChangeEvent, ShardNode, ShardUnavailable
from sharding.shard_map import ShardMap


class PartialResult(Exception):
    """Raised by :func:`scatter_gather` when ``allow_partial`` is False and a shard is missing."""

    def __init__(self, result: ScatterResult) -> None:
        super().__init__(f"missing shards: {result.missing}")
        self.result = result


@dataclass
class ScatterResult:
    """Merged rows plus which shards answered in time."""

    rows: list[tuple[object, Any]]
    shards_ok: list[str]
    shards_timed_out: list[str] = field(default_factory=list)
    shards_failed: list[str] = field(default_factory=list)
    latency_s: float = 0.0

    @property
    def missing(self) -> list[str]:
        """Shards whose rows are not in the result."""
        return sorted(self.shards_timed_out + self.shards_failed)

    @property
    def partial(self) -> bool:
        """True if any shard is missing."""
        return bool(self.missing)

    def as_dict(self) -> dict[str, object]:
        """JSON form served by ``GET /query``."""
        return {"rows": [{"key": k, "value": v} for k, v in self.rows], "partial": self.partial,
                "shards_ok": self.shards_ok, "shards_timed_out": self.shards_timed_out,
                "shards_failed": self.shards_failed, "latency_ms": round(self.latency_s * 1000, 3)}


def scatter_gather(
    nodes: Mapping[str, ShardNode],
    shard_map: ShardMap,
    fn: Callable[[ShardNode], list[tuple[object, Any]]],
    timeout_s: float,
    allow_partial: bool = True,
    metrics: Registry | None = None,
    request_id: str | None = None,
) -> ScatterResult:
    """Run ``fn`` on every shard of ``shard_map`` "in parallel" with a per-shard timeout.

    Each node's modelled :attr:`~ShardNode.latency` stands in for its response
    time: a shard slower than ``timeout_s`` is abandoned (its rows dropped), so
    the query takes ``min(timeout, slowest answer)`` instead of as long as the
    worst shard. Rows are sorted by key so results are deterministic.
    """
    result = ScatterResult([], [])
    slowest = 0.0
    for shard in shard_map.shard_names:
        node = nodes[shard]
        if node.latency > timeout_s:
            result.shards_timed_out.append(shard)
            slowest = timeout_s
            continue
        try:
            rows = fn(node)
        except ShardUnavailable:
            result.shards_failed.append(shard)
            continue
        result.rows.extend(rows)
        result.shards_ok.append(shard)
        slowest = max(slowest, node.latency)
    result.rows.sort(key=lambda kv: repr(kv[0]))
    result.latency_s = slowest
    if metrics is not None:
        metrics.counter("sharding_scatter_queries_total", "Scatter-gather queries by completeness.",
                        ("complete",)).inc(complete=str(not result.partial).lower())
        metrics.counter("sharding_scatter_shard_misses_total", "Shards missing from scatter-gather results.",
                        ("reason",))
        misses = metrics.get("sharding_scatter_shard_misses_total")
        if result.shards_timed_out:
            misses.inc(len(result.shards_timed_out), reason="timeout")
        if result.shards_failed:
            misses.inc(len(result.shards_failed), reason="unavailable")
    if result.partial:
        log_event("scatter_partial", request_id, missing=result.missing)
        if not allow_partial:
            raise PartialResult(result)
    return result


def find_by_local_index(nodes: Mapping[str, ShardNode], shard_map: ShardMap, field_name: str, term: Any,
                        timeout_s: float = 0.05, **kwargs) -> ScatterResult:
    """Scatter the lookup to every shard's local index (fresh, but asks all N shards)."""
    return scatter_gather(nodes, shard_map, lambda node: node.find(field_name, term), timeout_s, **kwargs)


class GlobalIndex:
    """A term-partitioned secondary index, maintained asynchronously from change events."""

    def __init__(self, field_name: str, shard_map: ShardMap) -> None:
        """Index ``value[field_name]``; partitions follow ``shard_map``."""
        self.field = field_name
        self.shard_map = shard_map
        self.partitions: dict[str, dict[Any, set[object]]] = {s: {} for s in shard_map.shard_names}
        self._term_of: dict[object, Any] = {}  # row key -> term currently indexed
        self._version: dict[object, int] = {}  # row key -> highest version applied
        self.applied = self.ignored = 0
        self._lock = threading.Lock()

    def partition_for(self, term: Any) -> str:
        """The index partition (shard) that holds ``term``."""
        return self.shard_map.shard_for(f"idx:{self.field}:{term!r}")

    def apply(self, event: ChangeEvent) -> bool:
        """Apply one change event; ignore duplicates and events older than what is indexed."""
        with self._lock:
            return self._apply(event)

    def _apply(self, event: ChangeEvent) -> bool:
        if event.version <= self._version.get(event.key, 0):
            self.ignored += 1
            return False
        self._version[event.key] = event.version
        old_term = self._term_of.pop(event.key, None)
        if old_term is not None:
            bucket = self.partitions[self.partition_for(old_term)].get(old_term)
            if bucket is not None:
                bucket.discard(event.key)
                if not bucket:
                    del self.partitions[self.partition_for(old_term)][old_term]
        value = event.new_value
        if isinstance(value, dict) and self.field in value:
            term = value[self.field]
            self.partitions.setdefault(self.partition_for(term), {}).setdefault(term, set()).add(event.key)
            self._term_of[event.key] = term
        self.applied += 1
        return True

    def lookup(self, term: Any) -> list[object]:
        """Row keys indexed under ``term`` (one partition, possibly stale)."""
        with self._lock:
            return sorted(self.partitions.get(self.partition_for(term), {}).get(term, set()), key=repr)


class GlobalIndexer:
    """Reads every node's outbox and applies the events to a :class:`GlobalIndex`."""

    def __init__(self, nodes: Mapping[str, ShardNode], index: GlobalIndex) -> None:
        """Turn on change events on every node and start reading from offset 0."""
        self.nodes = nodes
        self.index = index
        self.offsets = {name: 0 for name in nodes}
        self._lock = threading.Lock()
        for node in nodes.values():
            node.emit_changes = True

    def _watch_new_nodes(self) -> None:
        # A shard added by resharding must publish its changes too.
        for name, node in self.nodes.items():
            if not node.emit_changes:
                node.emit_changes = True
                self.offsets.setdefault(name, 0)

    def pending(self) -> int:
        """Events written by shards and not yet applied (the index lag, in events)."""
        self._watch_new_nodes()
        return sum(len(self.nodes[n].outbox) - self.offsets.get(n, 0) for n in self.nodes)

    def drain(self, max_events: int | None = None) -> int:
        """Apply up to ``max_events`` pending events, shard by shard. Returns events read."""
        with self._lock:
            return self._drain(max_events)

    def _drain(self, max_events: int | None) -> int:
        self._watch_new_nodes()
        read = 0
        for name in sorted(self.nodes):
            outbox = self.nodes[name].outbox
            start = self.offsets.get(name, 0)
            stop = len(outbox) if max_events is None else min(len(outbox), start + max_events - read)
            for event in outbox[start:stop]:
                self.index.apply(event)
            self.offsets[name] = stop
            read += stop - start
            if max_events is not None and read >= max_events:
                break
        return read


def find_by_global_index(router, index: GlobalIndex, term: Any) -> dict[str, object]:
    """Look ``term`` up in the global index, then read each row to drop stale hits.

    The index can only be *behind* the rows, so a hit whose row no longer has
    ``term`` is a stale entry: we filter it out by reading the row (one hop per
    hit). A row that has the term but is not indexed yet cannot be found this
    way; that is the eventual-consistency window.
    """
    rows, stale = [], 0
    for key in index.lookup(term):
        record = router.get(key)
        if record is not None and isinstance(record.value, dict) and record.value.get(index.field) == term:
            rows.append((key, record.value))
        else:
            stale += 1
    return {"rows": rows, "stale_entries": stale, "partition": index.partition_for(term)}


def changes_of(nodes: Iterable[ShardNode]) -> list[ChangeEvent]:
    """Every event in every outbox (tests use it to replay events in another order)."""
    return [e for node in nodes for e in node.outbox]
