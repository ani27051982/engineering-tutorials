"""The offline index build: query logs in, a versioned, immutable, checksummed snapshot out.

In production the read path never builds anything. A batch job (hourly or
daily: MapReduce, Spark, Flink in batch mode) reads the query-log rollups,
applies time decay (:mod:`autocomplete.aggregation`), drops rare and blocked
queries, picks shard boundaries and writes one **artifact** per build: the
scores of every kept query, split into shards, with a checksum. Serving
replicas download the artifact and load it into memory next to the one they
are serving (see :mod:`autocomplete.cluster`), so a deploy is a pointer flip
and a rollback is the same flip backwards.

Properties that matter, and where they are enforced:

* **Versioned**: every build gets the next version number from the
  :class:`SnapshotStore`; versions are never reused, even after a rollback.
* **Immutable**: the tries are frozen after the build (:meth:`Trie.freeze`),
  so a replica can share one between readers without a lock.
* **Checksummed**: one checksum for the whole build and one per shard. A
  replica recomputes its shard's checksum after loading it; a corrupt or
  truncated download is refused before it can serve.
* **Validated before it serves**: :func:`validate` refuses an empty build, a
  build that lost more than ``max_shrink_pct`` of the queries (a truncated
  log, a broken join), a build from *older* logs than the one serving (two
  builds racing), and a build that contains a blocked term.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import hashlib
import json
import threading
from collections.abc import Iterable, Mapping
from dataclasses import dataclass, field
from types import MappingProxyType

from autocomplete.aggregation import FrequencyAggregator
from autocomplete.safety import Blocklist
from autocomplete.sharding import balanced_boundaries, prefix_overlaps
from autocomplete.trie import Trie


def _digest(obj) -> str:
    return hashlib.blake2b(json.dumps(obj, separators=(",", ":")).encode(), digest_size=8).hexdigest()


def trie_checksum(trie: Trie) -> str:
    """Checksum of a trie's contents (its queries and scores, in order)."""
    return _digest([[q, s] for q, s in trie.items()])


@dataclass(frozen=True)
class IndexSnapshot:
    """One build. Everything in it is read-only once it is made."""

    version: int
    built_at: int
    watermark: int  # the build covers the query log up to this time
    boundaries: tuple[str, ...]
    shards: tuple[Trie, ...]
    shard_checksums: tuple[str, ...]
    checksum: str
    scores: Mapping[str, int] = field(repr=False)
    removed: tuple[str, ...] = ()  # blocked at build time

    @property
    def queries(self) -> int:
        """Number of queries in the index."""
        return len(self.scores)

    def shard_for_query(self, query: str) -> int:
        """Index of the shard that holds ``query``."""
        return bisect.bisect_right(self.boundaries, query) - 1

    def shards_for_prefix(self, prefix: str) -> list[int]:
        """Shards whose range may hold a completion of ``prefix``."""
        uppers = [*self.boundaries[1:], None]
        return [i for i, (lo, hi) in enumerate(zip(self.boundaries, uppers)) if prefix_overlaps(prefix, lo, hi)]

    def describe(self) -> dict:
        """Version, size, ranges and checksum (for ``/stats`` and deploy logs)."""
        return {"version": self.version, "built_at": self.built_at, "watermark": self.watermark,
                "queries": self.queries, "boundaries": list(self.boundaries), "checksum": self.checksum,
                "removed_by_blocklist": len(self.removed)}


class IndexBuilder:
    """Turns scores (or a query log) into an :class:`IndexSnapshot`."""

    def __init__(self, shards: int = 4, k: int = 10, blocklist: Blocklist | None = None,
                 boundaries: list[str] | None = None) -> None:
        """``boundaries`` fixes the shard ranges; otherwise each build balances ``shards`` by score."""
        if shards < 1:
            raise ValueError("at least one shard")
        if boundaries is not None and len(boundaries) != shards:
            raise ValueError("one boundary per shard")
        self.shard_count = shards
        self.k = k
        self.blocklist = blocklist
        self.boundaries = list(boundaries) if boundaries else None

    def build(self, scores: Mapping[str, int], version: int, built_at: int, watermark: int,
              boundaries: list[str] | None = None) -> IndexSnapshot:
        """Filter, split and build frozen tries; nothing is shared with the caller's ``scores``."""
        kept = {q: s for q, s in scores.items() if s > 0}
        removed: list[str] = []
        if self.blocklist is not None:
            kept, removed = self.blocklist.filter_scores(kept)
        bounds = boundaries or self.boundaries
        if bounds is None:
            bounds = balanced_boundaries(kept, self.shard_count) if len(kept) >= self.shard_count else \
                [""] + [chr(ord("a") + i) for i in range(1, self.shard_count)]
        if len(bounds) != self.shard_count or bounds[0] != "" or any(a >= b for a, b in zip(bounds, bounds[1:])):
            raise ValueError(f"{self.shard_count} increasing boundaries starting with \"\" expected, got {bounds}")
        tries = [Trie(self.k) for _ in bounds]
        for query, score in sorted(kept.items()):
            tries[bisect.bisect_right(bounds, query) - 1].set_score(query, score)
        for t in tries:
            t.freeze()
        ordered = sorted(kept.items())
        return IndexSnapshot(
            version=version, built_at=built_at, watermark=watermark, boundaries=tuple(bounds),
            shards=tuple(tries), shard_checksums=tuple(trie_checksum(t) for t in tries),
            checksum=_digest([list(bounds), ordered]), scores=MappingProxyType(dict(ordered)),
            removed=tuple(removed))

    def build_from_log(self, aggregator: FrequencyAggregator, as_of_ms: int, version: int,
                       built_at: int | None = None, boundaries: list[str] | None = None) -> IndexSnapshot:
        """Aggregate (decay, ``min_count``) as of ``as_of_ms`` and build."""
        aggregator.expire(as_of_ms)
        return self.build(aggregator.scores(as_of_ms), version, as_of_ms if built_at is None else built_at,
                          as_of_ms, boundaries)


def validate(candidate: IndexSnapshot, serving: IndexSnapshot | None, blocklist: Blocklist | None = None,
             max_shrink_pct: int = 20) -> list[str]:
    """Reasons not to serve ``candidate`` (empty list: it may be deployed)."""
    problems = []
    if not candidate.queries:
        problems.append("empty index")
    if serving is not None:
        if candidate.watermark < serving.watermark:
            problems.append(f"built from older logs (watermark {candidate.watermark}) than the serving "
                            f"version {serving.version} ({serving.watermark})")
        if candidate.queries * 100 < serving.queries * (100 - max_shrink_pct):
            problems.append(f"index shrank from {serving.queries} to {candidate.queries} queries "
                            f"(more than {max_shrink_pct}%)")
        if len(candidate.shards) != len(serving.shards):
            problems.append(f"{len(candidate.shards)} shards, the cluster serves {len(serving.shards)}")
    if blocklist is not None:
        blocked = [q for q in candidate.scores if blocklist.blocks(q)]
        if blocked:
            problems.append(f"{len(blocked)} blocked queries in the index, e.g. {blocked[0]!r}")
    return problems


class SnapshotStore:
    """Where builds are published (a blob store in production). Hands out version numbers."""

    def __init__(self, keep: int = 5) -> None:
        """Retain the newest ``keep`` builds (enough to roll back a few deploys)."""
        if keep < 2:
            raise ValueError("keep at least two builds, or there is nothing to roll back to")
        self.keep = keep
        self._builds: dict[int, IndexSnapshot] = {}
        self._next = 1
        self._lock = threading.Lock()

    def next_version(self) -> int:
        """Reserve the next version number (never reused)."""
        with self._lock:
            v = self._next
            self._next += 1
            return v

    def publish(self, snapshot: IndexSnapshot, in_use: Iterable[int] = ()) -> None:
        """Store a finished build; old ones beyond ``keep`` are deleted, except the versions ``in_use``.

        Builds are published before they are validated, so a row of refused
        builds would otherwise push the serving one out of the store.
        """
        with self._lock:
            if snapshot.version in self._builds:
                raise ValueError(f"version {snapshot.version} already published")
            self._builds[snapshot.version] = snapshot
            for v in sorted(set(sorted(self._builds)[:-self.keep]) - set(in_use)):
                del self._builds[v]

    def get(self, version: int) -> IndexSnapshot:
        """A published build (KeyError if unknown or deleted)."""
        with self._lock:
            return self._builds[version]

    def versions(self) -> list[int]:
        """Published versions still retained, oldest first."""
        with self._lock:
            return sorted(self._builds)
