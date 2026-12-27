"""A small time-series database: series, a head with out-of-order writes, 2 h blocks, an inverted index.

The design follows the Prometheus TSDB (and so Thanos, Cortex and Mimir, which
build on it):

* A **series** is a metric name plus a set of labels, for example
  ``http_requests_total{service="api",status="200"}``. Its identity is the
  sorted label set (``__name__`` is just one more label). Each new label value
  makes a new series: that is what "cardinality" means.
* New samples go to the **head**: per series, one open Gorilla chunk
  (:mod:`stores.gorilla`) plus closed chunks of up to 120 samples. Chunks are
  also cut at every 2 h block boundary, so a chunk never straddles two blocks.
* **Out-of-order** samples (older than the series' last sample) are accepted
  only inside ``ooo_window_ms`` of the newest sample the head has seen, into a
  small sorted buffer per series, and merged at query and compaction time. A
  sample with the same timestamp and the same value is an idempotent
  duplicate (a retried write); the same timestamp with another value is
  refused, so a retry can never silently change history.
* When the head has moved far enough past a 2 h window (by at least the
  out-of-order window, so no late sample can still arrive for it), the window
  is **compacted** into an immutable :class:`Block` with its own index, and
  the rollups for that window are computed (see :mod:`stores.rollup`). Series
  with no samples left in the head are then garbage collected: a series that
  stopped receiving samples (churn) stays in memory until this happens.
* An **inverted index** maps every label pair to the sorted set of series
  that have it (postings). A selector such as
  ``{__name__="http_requests_total",service="api",status=~"5.."}`` intersects the
  postings of its equality matchers, smallest first, and then filters by the
  regex and negative matchers.
* **Memory** is accounted with a documented model (:class:`MemoryModel`),
  not ``sys.getsizeof``, so the numbers are the same on every Python version.
* **Limits** protect the store from a cardinality explosion: a maximum
  number of series per metric name, and a maximum number of series and
  samples a single query may touch.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import re
from dataclasses import dataclass, field

from stores.gorilla import SAMPLES_PER_CHUNK, XORChunk, encode_series
from stores.linregex import Pattern, PatternTooCostly

Labels = tuple[tuple[str, str], ...]

HOUR_MS = 3_600_000
BLOCK_MS = 2 * HOUR_MS

#: Reasons a sample can be refused (also the label values of ``tsdb_samples_rejected_total``).
REJECT_REASONS = ("out_of_bounds", "too_far_in_future", "duplicate_conflict", "series_limit")
#: Longest label value accepted (every matcher reads it, and every sample carries it).
MAX_LABEL_VALUE = 2_048

_NAME = re.compile(r"[a-zA-Z_:][a-zA-Z0-9_:]*")
_LABEL = re.compile(r"[a-zA-Z_][a-zA-Z0-9_]*")


class QueryLimitError(Exception):
    """A query would touch more series or samples than the configured limit."""


def make_labels(d: dict[str, str]) -> Labels:
    """Validate and sort a label dict into the canonical tuple form (``__name__`` required)."""
    if "__name__" not in d or not _NAME.fullmatch(str(d["__name__"])):
        raise ValueError("a series needs a valid __name__")
    for k, v in d.items():
        if k != "__name__" and not _LABEL.fullmatch(k):
            raise ValueError(f"invalid label name {k!r}")
        if not isinstance(v, str) or v == "":
            raise ValueError(f"label {k!r} must be a non-empty string")
        if len(v) > MAX_LABEL_VALUE:
            raise ValueError(f"the value of label {k!r} is longer than {MAX_LABEL_VALUE:,} characters")
    return tuple(sorted((str(k), str(v)) for k, v in d.items()))


def series_key(labels: Labels) -> str:
    """Human-readable canonical form: ``name{a="1",b="2"}``."""
    d = dict(labels)
    name = d.pop("__name__")
    inner = ",".join(f'{k}="{v}"' for k, v in sorted(d.items()))
    return f"{name}{{{inner}}}"


def metric_name(labels: Labels) -> str:
    """The value of ``__name__``."""
    for k, v in labels:
        if k == "__name__":
            return v
    raise ValueError("no __name__")


@dataclass(frozen=True)
class Matcher:
    """One label matcher: ``=``, ``!=``, ``=~`` or ``!~`` (regexes are anchored, as in PromQL)."""

    name: str
    op: str
    value: str

    def __post_init__(self) -> None:
        if self.op not in ("=", "!=", "=~", "!~"):
            raise ValueError(f"unknown matcher op {self.op!r}")
        if self.op in ("=~", "!~"):
            # Raises PatternError (a ValueError) on a bad pattern. Kept with the matcher, so for one query.
            object.__setattr__(self, "_pattern", Pattern(self.value))

    def matches(self, value: str | None) -> bool:
        """Does a label value (``None`` when the label is absent, which reads as "") match?"""
        v = value or ""
        if self.op == "=":
            return v == self.value
        if self.op == "!=":
            return v != self.value
        # Not re.fullmatch: the pattern comes from the query, and re can take exponential time.
        try:
            hit = self._pattern.fullmatch(v)
        except PatternTooCostly as e:
            raise QueryLimitError(str(e)) from None
        return hit if self.op == "=~" else not hit


@dataclass(frozen=True)
class MemoryModel:
    """Bytes charged per part of the head (chosen to be in the range Prometheus operators report).

    * ``series_struct``: the in-memory series (ref, locks, pointers, the open
      chunk's preallocated buffer, mmap references).
    * ``label_ref``: each label of a series is a pair of references into the
      symbol table.
    * ``symbol_overhead``: each distinct string is stored once in the symbol
      table, plus its own length.
    * ``posting``: each series appears in the postings list of each of its label pairs.
    * ``postings_list``: fixed cost of one postings list (one per distinct label pair).
    * ``chunk_overhead``: per closed chunk (header, mmap reference), plus its encoded bytes.
    """

    series_struct: int = 600
    label_ref: int = 16
    symbol_overhead: int = 40
    posting: int = 8
    postings_list: int = 64
    chunk_overhead: int = 32


class MemSeries:
    """One series in the head."""

    __slots__ = ("ref", "labels", "chunks", "head", "ooo", "max_t", "last_append_t")

    def __init__(self, ref: int, labels: Labels) -> None:
        self.ref = ref
        self.labels = labels
        self.chunks: list[XORChunk] = []
        self.head = XORChunk()
        self.ooo: list[tuple[int, float]] = []
        self.max_t = -(1 << 62)
        self.last_append_t = self.max_t

    def samples(self, start: int, end: int) -> tuple[list[tuple[int, float]], int]:
        """Samples with ``start <= t <= end`` (in-order chunks merged with the OOO buffer), and chunks decoded."""
        out: list[tuple[int, float]] = []
        decoded = 0
        for c in [*self.chunks, self.head]:
            if c.count and c.max_t >= start and c.min_t <= end:
                decoded += 1
                out.extend(s for s in c.samples() if start <= s[0] <= end)
        if self.ooo:
            seen = {t for t, _ in out}
            out.extend(s for s in self.ooo if start <= s[0] <= end and s[0] not in seen)
            out.sort()
        return out, decoded


class Postings:
    """An inverted index from label pairs to series refs (used by the head and by every block)."""

    def __init__(self) -> None:
        self.by_pair: dict[tuple[str, str], set[int]] = {}
        self.values: dict[str, set[str]] = {}
        self.all: set[int] = set()

    def add(self, ref: int, labels: Labels) -> None:
        self.all.add(ref)
        for pair in labels:
            self.by_pair.setdefault(pair, set()).add(ref)
            self.values.setdefault(pair[0], set()).add(pair[1])

    def remove(self, ref: int, labels: Labels) -> None:
        self.all.discard(ref)
        for pair in labels:
            refs = self.by_pair.get(pair)
            if refs is None:
                continue
            refs.discard(ref)
            if not refs:
                del self.by_pair[pair]
                vals = self.values[pair[0]]
                vals.discard(pair[1])
                if not vals:
                    del self.values[pair[0]]

    def select(self, matchers: list[Matcher], labels_of) -> tuple[list[int], int]:
        """Refs matching every matcher, sorted, and the number of postings entries touched."""
        touched = 0
        sets: list[set[int]] = []
        for m in matchers:
            if m.op == "=" and m.value != "":
                s = self.by_pair.get((m.name, m.value), set())
                sets.append(s)
            elif m.op == "=~" and not m.matches(""):
                s: set[int] = set()
                for v in self.values.get(m.name, ()):
                    if m.matches(v):
                        s |= self.by_pair[(m.name, v)]
                sets.append(s)
        if sets:
            sets.sort(key=len)
            result = set(sets[0])
            touched += len(sets[0])
            for s in sets[1:]:
                touched += len(s)
                result &= s
        else:
            result = set(self.all)
            touched += len(result)
        rest = [m for m in matchers if not (m.op == "=" and m.value != "") and not (m.op == "=~" and not m.matches(""))]
        if rest:
            keep = []
            for ref in result:
                d = dict(labels_of(ref))
                if all(m.matches(d.get(m.name)) for m in rest):
                    keep.append(ref)
            result = set(keep)
        return sorted(result), touched


@dataclass
class Block:
    """An immutable 2 h block: chunks per series and its own postings."""

    min_t: int
    max_t: int
    series: dict[int, tuple[Labels, list[XORChunk]]] = field(default_factory=dict)
    postings: Postings = field(default_factory=Postings)

    @property
    def samples(self) -> int:
        return sum(c.count for _, chunks in self.series.values() for c in chunks)

    @property
    def size_bytes(self) -> int:
        return sum(c.size_bytes for _, chunks in self.series.values() for c in chunks)


@dataclass
class AppendStats:
    """What the head did with every sample it was offered."""

    appended: int = 0
    out_of_order: int = 0
    duplicates: int = 0
    rejected: dict[str, int] = field(default_factory=lambda: {r: 0 for r in REJECT_REASONS})
    series_created: int = 0
    series_removed: int = 0
    blocks_cut: int = 0


@dataclass
class QueryCost:
    """Work done by one select: what a query costs, and what the limits check."""

    series: int = 0
    postings: int = 0
    chunks: int = 0
    samples: int = 0

    def add(self, other: "QueryCost") -> None:
        self.series += other.series
        self.postings += other.postings
        self.chunks += other.chunks
        self.samples += other.samples


class TSDB:
    """The head, its blocks and its limits. Single-writer: callers serialise access (the service holds a lock)."""

    def __init__(
        self,
        block_ms: int = BLOCK_MS,
        ooo_window_ms: int = 10 * 60_000,
        max_series_per_metric: int | None = None,
        max_query_series: int = 50_000,
        max_query_samples: int = 20_000_000,
        memory: MemoryModel = MemoryModel(),
        rollups=None,
    ) -> None:
        """``rollups`` is an optional :class:`stores.rollup.Rollups` fed with every block that is cut."""
        self.block_ms = block_ms
        self.ooo_window_ms = ooo_window_ms
        self.max_series_per_metric = max_series_per_metric
        self.max_query_series = max_query_series
        self.max_query_samples = max_query_samples
        self.memory = memory
        self.rollups = rollups
        self.series: dict[int, MemSeries] = {}
        self.by_labels: dict[Labels, int] = {}
        self.index = Postings()
        self.per_metric: dict[str, int] = {}
        self.symbols: dict[str, int] = {}
        self.blocks: list[Block] = []
        self.head_max_t = -(1 << 62)
        self.head_min_block = None  # start of the oldest 2 h window still in the head
        self._next_ref = 1
        self._idle_since: int | None = None  # clock time at which `appended` was last seen to grow
        self._appended_seen = 0
        self.stats = AppendStats()
        self._decoded_chunk: XORChunk | None = None
        self._decoded_count = 0
        self._decoded: dict[int, float] = {}

    # ---------------------------------------------------------------- writes
    def _symbol(self, s: str, delta: int) -> None:
        n = self.symbols.get(s, 0) + delta
        if n:
            self.symbols[s] = n
        else:
            self.symbols.pop(s, None)

    @property
    def _margin_ms(self) -> int:
        """How far behind the newest sample a series may start, and how long a window stays open after its end."""
        return max(self.ooo_window_ms, self.block_ms // 2)

    def _create(self, labels: Labels) -> MemSeries | None:
        """A new series in the head and its index; ``None`` when its metric is at the series limit."""
        name = metric_name(labels)
        if self.max_series_per_metric is not None and self.per_metric.get(name, 0) >= self.max_series_per_metric:
            return None
        ref = self._next_ref
        self._next_ref += 1
        s = MemSeries(ref, labels)
        self.series[ref] = s
        self.by_labels[labels] = ref
        self.index.add(ref, labels)
        self.per_metric[name] = self.per_metric.get(name, 0) + 1
        for k, v in labels:
            self._symbol(k, 1)
            self._symbol(v, 1)
        self.stats.series_created += 1
        return s

    def append(self, labels: Labels, t: int, v: float) -> str:
        """Append one sample. Returns ``ok``, ``out_of_order`` (accepted late), ``duplicate``
        (idempotent repeat) or one of :data:`REJECT_REASONS`."""
        st = self.stats
        if self.head_min_block is not None and t < self.head_min_block:
            st.rejected["out_of_bounds"] += 1
            return "out_of_bounds"
        ref = self.by_labels.get(labels)
        s = self.series[ref] if ref is not None else None
        if s is None or t > s.max_t:
            # Even a new series may not start far in the past: the head only takes
            # samples within half a block (or the out-of-order window) of its newest one.
            # Checked before the series is created, so a refused sample leaves no empty series.
            if t < self.head_max_t - self._margin_ms:
                st.rejected["out_of_bounds"] += 1
                return "out_of_bounds"
            if s is None:
                s = self._create(labels)
                if s is None:
                    st.rejected["series_limit"] += 1
                    return "series_limit"
            head = s.head
            if head.count and (head.count >= SAMPLES_PER_CHUNK or t // self.block_ms != head.min_t // self.block_ms):
                s.chunks.append(head)
                head = s.head = XORChunk()
            head.append(t, v)
            s.max_t = t
            s.last_append_t = t
            if t > self.head_max_t:
                self.head_max_t = t
                if self.head_min_block is None:
                    # Other series may be a little behind this first sample, also across a block boundary.
                    self.head_min_block = ((t - self._margin_ms) // self.block_ms) * self.block_ms
            st.appended += 1
            return "ok"
        # t <= s.max_t: a duplicate or an out-of-order sample.
        existing = self._value_at(s, t)
        if existing is not None:
            if existing == v or (existing != existing and v != v):
                st.duplicates += 1
                return "duplicate"
            st.rejected["duplicate_conflict"] += 1
            return "duplicate_conflict"
        if t < self.head_max_t - self.ooo_window_ms:
            st.rejected["out_of_bounds"] += 1
            return "out_of_bounds"
        bisect.insort(s.ooo, (t, v))
        st.appended += 1
        st.out_of_order += 1
        return "out_of_order"

    def _value_at(self, s: MemSeries, t: int) -> float | None:
        """The value stored at exactly ``t``, if any (for duplicate detection)."""
        i = bisect.bisect_left(s.ooo, (t, float("-inf")))
        if i < len(s.ooo) and s.ooo[i][0] == t:
            return s.ooo[i][1]
        for c in [*s.chunks, s.head]:
            if c.count and c.min_t <= t <= c.max_t:
                # A retried batch asks about many timestamps of one chunk: decode it once.
                if self._decoded_chunk is not c or self._decoded_count != c.count:
                    self._decoded_chunk, self._decoded_count, self._decoded = c, c.count, dict(c.samples())
                return self._decoded.get(t)
        return None

    # ------------------------------------------------------------ compaction
    def _horizon(self, now: int | None) -> int:
        """The time the open windows are measured from: the newest sample, or the clock on an idle shard.

        A shard whose series all stopped gets no newer sample that would close its last windows. Once
        nothing has been appended for a whole margin, the clock closes them instead.
        """
        if now is None:
            return self.head_max_t
        if self._idle_since is None or self.stats.appended != self._appended_seen:
            self._idle_since, self._appended_seen = now, self.stats.appended
        return max(self.head_max_t, now) if now - self._idle_since >= self._margin_ms else self.head_max_t

    def _oldest_sample(self) -> int | None:
        """The time of the oldest sample in the head, or ``None`` when it holds none."""
        firsts = [c.min_t for s in self.series.values() for c in [*s.chunks, s.head] if c.count]
        firsts += [s.ooo[0][0] for s in self.series.values() if s.ooo]
        return min(firsts) if firsts else None

    def compact(self, now: int | None = None) -> list[Block]:
        """Cut every 2 h window that no sample may reach any more into a block; GC empty series.

        ``now`` (the service's clock) also closes the windows of a shard that gets no samples any more.
        Windows without samples are skipped, so a gap of years costs one step, not a block per 2 h.
        """
        cut: list[Block] = []
        horizon = self._horizon(now)
        while self.head_min_block is not None:
            # Wait until late samples for the window are impossible (OOO window) and half a block more.
            if horizon < self.head_min_block + self.block_ms + self._margin_ms:
                break
            closed = ((horizon - self._margin_ms) // self.block_ms) * self.block_ms  # all before this is closed
            oldest = self._oldest_sample()
            if oldest is None or oldest >= closed:
                self.head_min_block = closed
                break
            start = max(self.head_min_block, (oldest // self.block_ms) * self.block_ms)
            end = start + self.block_ms
            block = Block(start, end - 1)
            removed: list[int] = []
            for ref, s in self.series.items():
                old = [c for c in s.chunks if c.max_t < end]
                samples = [x for c in old for x in c.samples()]
                if s.head.count and s.head.max_t < end:
                    samples += s.head.samples()
                    old.append(s.head)
                    s.head = XORChunk()
                late = [x for x in s.ooo if x[0] < end]
                if late:
                    have = {t for t, _ in samples}
                    samples = sorted(samples + [x for x in late if x[0] not in have])
                    s.ooo = [x for x in s.ooo if x[0] >= end]
                if old:
                    s.chunks = [c for c in s.chunks if c.max_t >= end]
                if samples:
                    block.series[ref] = (s.labels, encode_series(samples))
                    block.postings.add(ref, s.labels)
                    if self.rollups is not None:
                        self.rollups.add(s.labels, samples)
                if not s.chunks and not s.head.count and not s.ooo:
                    removed.append(ref)
            for ref in removed:
                self._remove_series(ref)
            self.blocks.append(block)
            cut.append(block)
            self.head_min_block = end
            self.stats.blocks_cut += 1
        return cut

    def _remove_series(self, ref: int) -> None:
        s = self.series.pop(ref)
        del self.by_labels[s.labels]
        self.index.remove(ref, s.labels)
        name = metric_name(s.labels)
        self.per_metric[name] -= 1
        if not self.per_metric[name]:
            del self.per_metric[name]
        for k, v in s.labels:
            self._symbol(k, -1)
            self._symbol(v, -1)
        self.stats.series_removed += 1

    def drop_blocks_before(self, t: int) -> int:
        """Retention for raw data: drop blocks that end before ``t``. Returns how many were dropped."""
        keep = [b for b in self.blocks if b.max_t >= t]
        dropped = len(self.blocks) - len(keep)
        self.blocks = keep
        return dropped

    # ----------------------------------------------------------------- reads
    def _match(self, matchers: list[Matcher], start: int, end: int):
        """Index lookups only: ``([(block, refs)] for the blocks in range, head refs, postings touched)``."""
        in_blocks, total = [], 0
        for b in self.blocks:
            if b.max_t >= start and b.min_t <= end:
                refs, touched = b.postings.select(matchers, lambda r, b=b: b.series[r][0])
                in_blocks.append((b, refs))
                total += touched
        refs, touched = self.index.select(matchers, lambda r: self.series[r].labels)
        return in_blocks, refs, total + touched

    def _labels_of(self, in_blocks, head_refs) -> set[Labels]:
        found = {self.series[r].labels for r in head_refs}
        for b, refs in in_blocks:
            found.update(b.series[r][0] for r in refs)
        return found

    def matching_labels(self, matchers: list[Matcher], start: int, end: int) -> set[Labels]:
        """The series a select would read, from the postings of the head and of the blocks (nothing decoded)."""
        in_blocks, head_refs, _ = self._match(matchers, start, end)
        return self._labels_of(in_blocks, head_refs)

    def select(self, matchers: list[Matcher], start: int, end: int,
               sample_budget: int | None = None) -> tuple[list[tuple[Labels, list]], QueryCost]:
        """Every series matching ``matchers`` with its samples in ``[start, end]``, from blocks and head.

        The series limit is checked before any chunk is decoded. The sample limit (``sample_budget`` is
        what other shards left of it) stops the select as soon as it is passed.
        """
        cost = QueryCost()
        budget = self.max_query_samples if sample_budget is None else sample_budget
        in_blocks, head_refs, cost.postings = self._match(matchers, start, end)
        n = len(self._labels_of(in_blocks, head_refs))
        if n > self.max_query_series:
            raise QueryLimitError(f"query selects {n:,} series, limit {self.max_query_series:,}")
        merged: dict[Labels, list[tuple[int, float]]] = {}
        read = 0

        def take(labels: Labels, samples: list[tuple[int, float]]) -> None:
            nonlocal read
            read += len(samples)
            if read > budget:
                raise QueryLimitError(f"query reads more than {self.max_query_samples:,} samples")
            if samples:
                merged.setdefault(labels, []).extend(samples)

        for b, refs in in_blocks:
            for ref in refs:
                labels, chunks = b.series[ref]
                for c in chunks:
                    if c.max_t >= start and c.min_t <= end:
                        cost.chunks += 1
                        take(labels, [x for x in c.samples() if start <= x[0] <= end])
        for ref in head_refs:
            s = self.series[ref]
            samples, decoded = s.samples(start, end)
            cost.chunks += decoded
            take(s.labels, samples)
        out = []
        for labels in sorted(merged):
            samples = merged[labels]
            samples.sort()
            cost.samples += len(samples)
            out.append((labels, samples))
        cost.series = len(out)
        return out, cost

    def head_series_count(self, matchers: list[Matcher]) -> int:
        """How many head series match (an index lookup only, no chunk is decoded)."""
        return len(self.index.select(matchers, lambda r: self.series[r].labels)[0])

    # ---------------------------------------------------------------- sizing
    @property
    def active_series(self) -> int:
        return len(self.series)

    def head_samples(self) -> int:
        return sum(s.head.count + sum(c.count for c in s.chunks) + len(s.ooo) for s in self.series.values())

    def head_chunk_bytes(self) -> int:
        return sum(s.head.size_bytes + sum(c.size_bytes for c in s.chunks) for s in self.series.values())

    def memory_bytes(self) -> dict[str, int]:
        """Modelled head memory, by part (see :class:`MemoryModel`)."""
        m = self.memory
        n = len(self.series)
        label_refs = sum(len(s.labels) for s in self.series.values())
        chunks = sum(len(s.chunks) for s in self.series.values())
        parts = {
            "series": n * m.series_struct,
            "labels": label_refs * m.label_ref,
            "symbols": sum(len(k) + m.symbol_overhead for k in self.symbols),
            "postings": label_refs * m.posting + len(self.index.by_pair) * m.postings_list,
            "chunks": self.head_chunk_bytes() + chunks * m.chunk_overhead + 16 * sum(len(s.ooo) for s in self.series.values()),
        }
        parts["total"] = sum(parts.values())
        return parts
