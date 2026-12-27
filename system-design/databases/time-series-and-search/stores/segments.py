"""One search shard, Lucene style: immutable segments, refresh, tombstones, merges, a translog.

This is how Lucene (and so Elasticsearch, OpenSearch and Solr) keeps an
inverted index that is fast to search *and* takes writes:

* **Segments are immutable.** A segment is a small, complete inverted index:
  for every term the sorted list of documents that contain it, with the term
  frequency (postings), plus every document's length and stored source.
  Immutability makes segments cache friendly, lock free to read, and safe to
  copy to a replica as files.
* **Writes go to an in-memory buffer**, and to the **translog** (a write-ahead
  log) so they survive a crash. A buffered document is *not searchable*.
* **Refresh** (every ``refresh_interval_ms``, 1 s by default in Elasticsearch)
  turns the buffer into a new segment and opens a new searcher that includes
  it. That is "near real time": a write becomes visible to search at the next
  refresh, not when it is acknowledged. A ``GET`` by id is real time, because
  it reads the version map, not the searcher.
* **Deletes are tombstones.** A segment cannot change, so deleting or
  updating a document marks it in that segment's live-docs set. The document
  still counts in the segment's statistics (document count, document
  frequency of its terms, total length) until a merge rewrites the segment
  without it, which is why deletes skew scores for a while.
* **Merges** rewrite several segments into one, dropping deleted documents.
  Many small segments make every search visit many postings lists; merging
  keeps their number down, at the cost of rewriting data (write amplification).
  The policy here is tiered: when ``merge_factor`` segments of the same size
  tier exist they are merged, and a segment that is more than half deleted is
  rewritten on its own.
* **Flush** commits the segments to disk and trims the translog. A **crash**
  loses the buffer and every uncommitted segment; recovery starts from the last
  commit and replays the translog. With ``translog_durability="request"`` every
  acknowledged write was fsynced first; with ``"async"`` the translog is fsynced
  every ``sync_interval_ms`` and a crash loses what came after the last sync.

Scoring is BM25 (Lucene's default since 6.0)::

    idf(t)   = ln(1 + (N - df + 0.5) / (df + 0.5))
    score(d) = sum over query terms of idf(t) * tf * (k1 + 1) / (tf + k1 * (1 - b + b * len(d) / avg_len))

with ``k1 = 1.2`` and ``b = 0.75``. ``N``, ``df`` and ``avg_len`` are shard-local
unless the caller passes global statistics (see :mod:`stores.searchcluster`).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import math
from dataclasses import dataclass, field

from stores.analysis import analyze

K1 = 1.2
B = 0.75


def doc_text(source: dict) -> str:
    """The text that is indexed: the title and the body."""
    return f"{source.get('title', '')} {source.get('body', '')}"


class Segment:
    """An immutable inverted index over a batch of documents, plus a mutable live-docs (tombstone) set."""

    __slots__ = ("name", "ids", "versions", "sources", "terms", "lengths", "postings", "deleted", "sum_len")

    def __init__(self, name: str, docs: list[tuple[str, int, dict, list[str]]]) -> None:
        """``docs`` are ``(id, version, source, terms)``."""
        self.name = name
        self.ids = [d[0] for d in docs]
        self.versions = [d[1] for d in docs]
        self.sources = [d[2] for d in docs]
        self.terms = [d[3] for d in docs]  # kept so a merge does not analyse the text again
        self.lengths = [len(d[3]) for d in docs]
        self.sum_len = sum(self.lengths)
        postings: dict[str, tuple[list[int], list[int]]] = {}
        for local, (_, _, _, terms) in enumerate(docs):
            tf: dict[str, int] = {}
            for t in terms:
                tf[t] = tf.get(t, 0) + 1
            for t, n in tf.items():
                p = postings.get(t)
                if p is None:
                    postings[t] = ([local], [n])
                else:
                    p[0].append(local)
                    p[1].append(n)
        self.postings = postings
        self.deleted: set[int] = set()

    @property
    def doc_count(self) -> int:
        """Documents in the segment, deleted ones included (what the statistics count)."""
        return len(self.ids)

    @property
    def live_count(self) -> int:
        return len(self.ids) - len(self.deleted)

    @property
    def postings_count(self) -> int:
        return sum(len(p[0]) for p in self.postings.values())

    def df(self, term: str) -> int:
        p = self.postings.get(term)
        return len(p[0]) if p else 0

    def live_docs(self) -> list[tuple[str, int, dict, list[str]]]:
        """The documents that survive a merge."""
        return [(self.ids[i], self.versions[i], self.sources[i], self.terms[i])
                for i in range(len(self.ids)) if i not in self.deleted]


@dataclass
class TermStats:
    """Collection statistics BM25 needs: documents, total length, and document frequency per term."""

    docs: int = 0
    sum_len: int = 0
    df: dict[str, int] = field(default_factory=dict)

    def add(self, other: "TermStats") -> None:
        self.docs += other.docs
        self.sum_len += other.sum_len
        for t, n in other.df.items():
            self.df[t] = self.df.get(t, 0) + n

    @property
    def avg_len(self) -> float:
        return self.sum_len / self.docs if self.docs else 1.0

    def idf(self, term: str) -> float:
        df = self.df.get(term, 0)
        return math.log(1 + (self.docs - df + 0.5) / (df + 0.5))


@dataclass
class ShardHits:
    """One shard's answer: its top k, how many documents matched, and the work it did."""

    top: list[tuple[float, str, dict]]
    total: int
    segments: int
    postings: int


@dataclass
class ShardStats:
    """Counters of one shard copy."""

    indexed: int = 0
    deleted: int = 0
    noops: int = 0
    stale: int = 0
    conflicts: int = 0
    refreshes: int = 0
    segments_created: int = 0
    merges: int = 0
    merged_docs: int = 0
    flushes: int = 0
    crashes: int = 0
    replayed: int = 0
    lost: int = 0


class ShardIndex:
    """One copy of one shard: version map, buffer, translog, searchable segments, merges, commits."""

    def __init__(self, name: str, clock, refresh_interval_ms: float | None = 1_000, refresh_offset_ms: float = 0,
                 merge_factor: int = 10, translog_durability: str = "request", sync_interval_ms: float = 5_000,
                 flush_threshold_ops: int = 10_000) -> None:
        """``refresh_interval_ms=None`` disables periodic refresh (bulk loading). A periodic refresh that finds
        ``flush_threshold_ops`` writes in the translog also flushes, so the translog cannot grow for ever."""
        if translog_durability not in ("request", "async"):
            raise ValueError("translog_durability must be 'request' or 'async'")
        self.name = name
        self.clock = clock
        self.refresh_interval_ms = refresh_interval_ms
        self.refresh_offset_ms = refresh_offset_ms
        self.merge_factor = merge_factor
        self.translog_durability = translog_durability
        self.sync_interval_ms = sync_interval_ms
        self.flush_threshold_ops = flush_threshold_ops
        self.segments: list[Segment] = []
        self.buffer: list[tuple[str, int, dict, list[str]]] = []
        self.pending_deletes: set[str] = set()
        self.live: dict[str, tuple[int, dict | None]] = {}  # version map: id -> (version, source or None if deleted)
        self.loc: dict[str, tuple[Segment, int]] = {}  # searchable copy of each id
        self.translog: list[tuple[int, str, str, int, dict | None]] = []
        self.seq = 0
        self.synced_seq = 0
        self.last_sync = clock.now_ms()
        self._seg_no = 0
        self._committed: tuple | None = None
        self.next_refresh = self._next_after(clock.now_ms())
        self.stats = ShardStats()
        self.down = False
        self.slow_ms = 0.0

    # ----------------------------------------------------------------- writes
    def _log(self, op: str, doc_id: str, version: int, source: dict | None) -> None:
        self.seq += 1
        self.translog.append((self.seq, op, doc_id, version, source))
        if self.translog_durability == "request":
            self.synced_seq = self.seq

    def index(self, doc_id: str, source: dict, version: int | None = None, version_type: str = "internal",
              if_version: int | None = None) -> tuple[str, int]:
        """Index or replace a document. Returns ``(result, version)``.

        ``created`` / ``updated``: applied. ``noop``: the same external version
        and source again (a retried write: idempotent). ``stale``: an external
        version older than the current one (a reordered, late write: ignored).
        ``conflict``: same external version with another source, or
        ``if_version`` does not match (optimistic concurrency control).
        """
        cur = self.live.get(doc_id)
        cur_v = cur[0] if cur else 0
        if if_version is not None and if_version != cur_v:
            self.stats.conflicts += 1
            return "conflict", cur_v
        if version_type == "external":
            if version is None or version < 1:
                raise ValueError("external versioning needs a version >= 1")
            if cur and version < cur_v:
                self.stats.stale += 1
                return "stale", cur_v
            if cur and version == cur_v:
                if cur[1] == source:
                    self.stats.noops += 1
                    return "noop", cur_v
                self.stats.conflicts += 1
                return "conflict", cur_v
            new_v = version
        else:
            new_v = cur_v + 1
        self._log("index", doc_id, new_v, source)
        self._apply_index(doc_id, new_v, source)
        return ("updated" if cur and cur[1] is not None else "created"), new_v

    def _apply_index(self, doc_id: str, version: int, source: dict) -> None:
        self.live[doc_id] = (version, source)
        self.buffer.append((doc_id, version, source, analyze(doc_text(source))))
        if doc_id in self.loc:
            self.pending_deletes.add(doc_id)
        self.stats.indexed += 1

    def delete(self, doc_id: str) -> tuple[str, int]:
        """Delete by id: a tombstone, visible to search at the next refresh."""
        cur = self.live.get(doc_id)
        if not cur or cur[1] is None:
            return "not_found", cur[0] if cur else 0
        self._log("delete", doc_id, cur[0] + 1, None)
        self._apply_delete(doc_id, cur[0] + 1)
        return "deleted", cur[0] + 1

    def _apply_delete(self, doc_id: str, version: int) -> None:
        self.live[doc_id] = (version, None)
        if doc_id in self.loc:
            self.pending_deletes.add(doc_id)
        self.stats.deleted += 1

    def get(self, doc_id: str) -> tuple[int, dict] | None:
        """Real-time get from the version map (sees writes that are not searchable yet)."""
        cur = self.live.get(doc_id)
        return cur if cur and cur[1] is not None else None

    def is_searchable(self, doc_id: str) -> bool:
        """Is the current version of the document (or its deletion) what a search on this copy sees?"""
        cur, hit = self.live.get(doc_id), self.loc.get(doc_id)
        if cur is None or cur[1] is None:
            return hit is None
        return hit is not None and hit[0].versions[hit[1]] == cur[0]

    # ---------------------------------------------------------------- refresh
    def _next_after(self, now: float) -> float:
        if self.refresh_interval_ms is None:
            return math.inf
        k = math.floor((now - self.refresh_offset_ms) / self.refresh_interval_ms) + 1
        return self.refresh_offset_ms + k * self.refresh_interval_ms

    def refresh(self) -> Segment | None:
        """Make every buffered write searchable: apply tombstones, write a new segment, maybe merge."""
        for doc_id in self.pending_deletes:
            hit = self.loc.pop(doc_id, None)
            if hit is not None:
                hit[0].deleted.add(hit[1])
        self.pending_deletes.clear()
        latest: dict[str, tuple[str, int, dict, list[str]]] = {}
        for d in self.buffer:
            cur = self.live.get(d[0])
            if cur and cur[0] == d[1] and cur[1] is not None:
                latest[d[0]] = d
        self.buffer = []
        seg = None
        if latest:
            self._seg_no += 1
            seg = Segment(f"{self.name}_{self._seg_no}", list(latest.values()))
            for i, doc_id in enumerate(seg.ids):
                self.loc[doc_id] = (seg, i)
            self.segments.append(seg)
            self.stats.segments_created += 1
        self.stats.refreshes += 1
        self.next_refresh = self._next_after(self.clock.now_ms())
        self._maybe_merge()
        return seg

    def _tier(self, seg: Segment) -> int:
        # Whole-number steps: math.log(1000, 10) is 2.9999999999999996 and would put 1,000 documents one tier low.
        tier, n = 0, seg.doc_count
        while n >= self.merge_factor:
            n //= self.merge_factor
            tier += 1
        return tier

    def _merge(self, group: list[Segment]) -> None:
        docs = [d for s in group for d in s.live_docs()]
        for s in group:
            self.segments.remove(s)
        self.stats.merges += 1
        self.stats.merged_docs += len(docs)
        if not docs:
            return
        self._seg_no += 1
        seg = Segment(f"{self.name}_{self._seg_no}", docs)
        for i, doc_id in enumerate(seg.ids):
            self.loc[doc_id] = (seg, i)
        self.segments.append(seg)

    def _maybe_merge(self) -> None:
        while True:
            heavy = [s for s in self.segments if s.doc_count and len(s.deleted) * 2 > s.doc_count]
            if heavy:
                self._merge([heavy[0]])
                continue
            tiers: dict[int, list[Segment]] = {}
            for s in self.segments:
                tiers.setdefault(self._tier(s), []).append(s)
            full = [t for t, segs in sorted(tiers.items()) if len(segs) >= self.merge_factor]
            if not full:
                return
            self._merge(sorted(tiers[full[0]], key=lambda s: s.doc_count)[: self.merge_factor])

    def force_merge(self) -> None:
        """Merge everything into one segment (what you do to a read-only index)."""
        if len(self.segments) > 1 or any(s.deleted for s in self.segments):
            self._merge(list(self.segments))

    def tick(self) -> bool:
        """Refresh if the interval elapsed, fsync or flush the translog if due; True if a refresh ran."""
        now = self.clock.now_ms()
        if self.translog_durability == "async" and now - self.last_sync >= self.sync_interval_ms:
            self.synced_seq = self.seq
            self.last_sync = now
        if now >= self.next_refresh:
            self.refresh()
            if len(self.translog) >= self.flush_threshold_ops:
                self._commit()
            return True
        return False

    # ------------------------------------------------------ durability, crash
    def flush(self) -> None:
        """Refresh, commit every segment and trim the translog (Elasticsearch's flush; "disk" is a copy here)."""
        self.refresh()
        self._commit()

    def _commit(self) -> None:
        """What a crash can reopen: every segment, right after a refresh emptied the buffer."""
        self.synced_seq = self.seq
        self._committed = (
            [(s, set(s.deleted)) for s in self.segments],
            dict(self.live), dict(self.loc), self.seq, self._seg_no,
        )
        self.translog = []
        self.stats.flushes += 1

    def crash_and_recover(self) -> dict:
        """Lose everything in memory; reopen the last commit and replay the fsynced translog."""
        self.stats.crashes += 1
        if self._committed:
            segs, live, loc, seq, seg_no = self._committed
            for s, deleted in segs:
                s.deleted = set(deleted)
            self.segments = [s for s, _ in segs]
            self.live, self.loc = dict(live), dict(loc)
            self.seq, self._seg_no = seq, seg_no
        else:
            self.segments, self.live, self.loc, self.seq = [], {}, {}, 0
        self.buffer, self.pending_deletes = [], set()
        replay = [op for op in self.translog if op[0] <= self.synced_seq]
        lost = len(self.translog) - len(replay)
        self.translog = []
        for _, op, doc_id, version, source in replay:
            self.seq += 1
            self.translog.append((self.seq, op, doc_id, version, source))
            if op == "index":
                self._apply_index(doc_id, version, source)
            else:
                self._apply_delete(doc_id, version)
        self.synced_seq = self.seq
        self.stats.replayed += len(replay)
        self.stats.lost += lost
        self.refresh()
        return {"replayed": len(replay), "lost": lost}

    # ------------------------------------------------------------------ reads
    def term_stats(self, terms: list[str]) -> TermStats:
        """Shard-local collection statistics (deleted documents included, as in Lucene)."""
        st = TermStats()
        for s in self.segments:
            st.docs += s.doc_count
            st.sum_len += s.sum_len
            for t in terms:
                n = s.df(t)
                if n:
                    st.df[t] = st.df.get(t, 0) + n
        return st

    def search(self, terms: list[str], k: int = 10, stats: TermStats | None = None,
               operator: str = "or") -> ShardHits:
        """BM25 top-k over the searchable segments, with local or the given global statistics."""
        st = stats if stats is not None else self.term_stats(terms)
        uniq = list(dict.fromkeys(terms))
        # norm(len) = k1 * (1 - b + b * len / avg_len) = c0 + c1 * len
        c0, c1 = K1 * (1 - B), K1 * B / st.avg_len
        postings = 0
        best: list[tuple[float, str, int, Segment]] = []
        total = 0
        for seg in self.segments:
            acc: dict[int, float] = {}
            hits: dict[int, int] = {}
            lengths, deleted = seg.lengths, seg.deleted
            for t in uniq:
                p = seg.postings.get(t)
                if not p:
                    continue
                docs, tfs = p
                postings += len(docs)
                w = st.idf(t) * (K1 + 1)
                get = acc.get
                for local, tf in zip(docs, tfs):
                    if deleted and local in deleted:
                        continue
                    acc[local] = get(local, 0.0) + w * tf / (tf + c0 + c1 * lengths[local])
                    if operator == "and":
                        hits[local] = hits.get(local, 0) + 1
            if operator == "and":
                acc = {d: sc for d, sc in acc.items() if hits[d] == len(uniq)}
            total += len(acc)
            ids = seg.ids
            best += heapq.nsmallest(k, ((-sc, ids[d], d, seg) for d, sc in acc.items()), key=lambda x: x[:2])
        best.sort(key=lambda x: x[:2])
        top = [(-neg, doc_id, seg.sources[d]) for neg, doc_id, d, seg in best[:k]]
        return ShardHits(top, total, len(self.segments), postings)

    # ---------------------------------------------------------------- sizing
    @property
    def doc_count(self) -> int:
        return sum(s.doc_count for s in self.segments)

    @property
    def live_docs(self) -> int:
        return sum(s.live_count for s in self.segments)

    @property
    def deleted_docs(self) -> int:
        return sum(len(s.deleted) for s in self.segments)
