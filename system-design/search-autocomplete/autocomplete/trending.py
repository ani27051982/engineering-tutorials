"""A real-time trending layer, merged with the snapshot at query time.

The index snapshot is rebuilt from the query log every hour or so (see
:mod:`autocomplete.snapshot`). When something happens (an earthquake, a
final, an eclipse) people search for it *now*, and an hour without the
obvious suggestion is a visible failure. The usual answer is a second, small
index fed by the live stream of searches and merged with the snapshot on
every request:

* Searches are counted in short **buckets** (one minute by default) and only
  **closed** buckets are used, so a half-full bucket never makes a query look
  like it is fading. A query is seen within one bucket of the burst.
* The layer counts **distinct users** per query, not searches: a bot that
  searches one phrase 10,000 times counts once. Together with ``min_users``
  this is the main defence against people trying to push a phrase into
  everyone's suggestions. It only works if the user names are real: one script
  can invent any number of names, so the HTTP API records a search for a user
  only with that user's signed token (:mod:`autocomplete.identity`).
* "Trending" means **more than expected**, not merely popular. The expected
  share of a query comes from the serving snapshot (the *baseline*): with
  ``weather`` at 20% of all index points, 20% of today's searches being
  ``weather`` is normal. A query qualifies when its share of the window is at
  least ``min_lift_x100 / 100`` times its share of the index (queries absent
  from the index have infinite lift and only need ``min_users``).
* The score is put on the snapshot's scale: the points the query *would* have
  in the index if its share of the window held
  (``users * baseline_total // window_total``). So a trending query and an
  indexed one compare directly, and :func:`blend_trending` can rank them
  together while capping trending entries at ``slots`` of the ``k``.

When the next build includes the burst, the new baseline makes its lift fall
back near 1 and the layer stops boosting it: the snapshot takes over.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections.abc import Mapping

from autocomplete.aggregation import SCALE
from autocomplete.clock import Clock
from autocomplete.safety import Blocklist
from autocomplete.text import normalize
from autocomplete.trie import Trie


class TrendingLayer:
    """Distinct users per query in sliding buckets; a small trie of what trends. Thread-safe."""

    def __init__(
        self,
        clock: Clock,
        bucket_ms: int = 60_000,
        window_buckets: int = 10,
        min_users: int = 20,
        min_lift_x100: int = 300,
        k: int = 10,
        blocklist: Blocklist | None = None,
    ) -> None:
        """Count in ``bucket_ms`` buckets, look at the last ``window_buckets`` closed ones."""
        if bucket_ms < 1 or window_buckets < 1 or min_users < 1 or min_lift_x100 < 100:
            raise ValueError("bucket, window and min_users must be positive and the lift at least 1x")
        self.clock = clock
        self.bucket_ms = bucket_ms
        self.window_buckets = window_buckets
        self.min_users = min_users
        self.min_lift_x100 = min_lift_x100
        self.k = k
        self.blocklist = blocklist
        self._buckets: dict[int, dict[str, set[str]]] = {}
        self._baseline: dict[str, int] = {}
        self._baseline_total = 0
        self._built_for: tuple[int, int, int] | None = None  # (bucket, baseline generation, blocklist version)
        self._baseline_gen = 0
        self._trie = Trie(k).freeze()
        self._rows: list[dict] = []
        self._lock = threading.Lock()
        self.recorded = 0
        self.rejected = 0

    def bucket_of(self, ts_ms: int) -> int:
        """Index of the bucket that contains ``ts_ms``."""
        return ts_ms // self.bucket_ms

    def set_baseline(self, scores: Mapping[str, int]) -> None:
        """Expected popularity: the scores of the snapshot now being served."""
        copy, total = dict(scores), sum(scores.values())  # millions of entries: not while keystrokes wait
        with self._lock:
            self._baseline = copy
            self._baseline_total = total
            self._baseline_gen += 1

    def record(self, raw_query: str, user: str) -> str | None:
        """Count one submitted search by ``user``; return the normalised query, or None if refused."""
        query = normalize(raw_query)
        if not query or not user or (self.blocklist is not None and self.blocklist.blocks(query)):
            with self._lock:
                self.rejected += 1
            return None
        now = self.clock.now_ms()
        with self._lock:
            bucket = self.bucket_of(now)
            self._buckets.setdefault(bucket, {}).setdefault(query, set()).add(user)
            self.recorded += 1
            oldest = bucket - self.window_buckets
            for b in [b for b in self._buckets if b < oldest]:
                del self._buckets[b]  # out of the window: forget it
        return query

    def _refresh(self) -> None:
        """Rebuild the trending trie when a bucket closed, the baseline or the blocklist changed."""
        current = self.bucket_of(self.clock.now_ms())
        key = (current, self._baseline_gen, self.blocklist.version if self.blocklist else 0)
        if key == self._built_for:
            return
        users: dict[str, set[str]] = {}
        for b in range(current - self.window_buckets, current):  # closed buckets only
            for q, who in self._buckets.get(b, {}).items():
                users.setdefault(q, set()).update(who)
        total = sum(len(u) for u in users.values())
        rows = []
        for q, who in sorted(users.items()):
            n = len(who)
            if n < self.min_users or (self.blocklist is not None and self.blocklist.blocks(q)):
                continue
            expected = self._baseline.get(q, 0)
            # share_window / share_index >= lift, in integers:
            # n / total >= lift * expected / baseline_total
            if expected and n * self._baseline_total * 100 < self.min_lift_x100 * expected * total:
                continue
            score = n * self._baseline_total // total if self._baseline_total else n * SCALE
            lift_x100 = (n * self._baseline_total * 100 // (expected * total)) if expected else None
            rows.append({"query": q, "users": n, "score": score, "lift_x100": lift_x100})
        trie = Trie(self.k)
        for r in rows:
            if r["score"]:
                trie.set_score(r["query"], r["score"])
        self._trie = trie.freeze()
        self._rows = sorted(rows, key=lambda r: (-r["score"], r["query"]))
        self._built_for = key

    def top(self, prefix: str, k: int = 5) -> list[tuple[str, int]]:
        """Trending completions of ``prefix`` (already normalised), best first."""
        with self._lock:
            self._refresh()
            trie = self._trie
        return trie.top(prefix, min(k, self.k))

    def trending(self) -> list[dict]:
        """What trends right now: ``{"query", "users", "score", "lift_x100"}`` per query, best first."""
        with self._lock:
            self._refresh()
            return [dict(r) for r in self._rows]


def blend_trending(rows: list[dict], trending: list[tuple[str, int]], k: int, slots: int,
                   prefix: str = "") -> list[dict]:
    """Merge snapshot rows with trending completions; at most ``slots`` trending-only entries.

    ``rows`` are suggestion dicts (``query``, ``score``, ``fuzzy``,
    ``matched_prefix``, ``source``). A query in both keeps the higher score; it
    is labelled ``trending`` only if the trending score is the higher one. The
    order is the usual ``(-score, fuzzy, query)``.
    """
    merged = {r["query"]: dict(r) for r in rows}
    for query, score in trending:
        if query in merged:
            if score > merged[query]["score"]:
                merged[query].update(score=score, source="trending", fuzzy=False, matched_prefix=prefix)
        else:
            merged[query] = {"query": query, "score": score, "fuzzy": False, "matched_prefix": prefix,
                             "source": "trending", "trending_only": True}
    ranked = sorted(merged.values(), key=lambda r: (-r["score"], r["fuzzy"], r["query"]))
    out, used = [], 0
    for r in ranked:
        if r.pop("trending_only", False):
            if used >= slots:
                continue
            used += 1
        out.append(r)
        if len(out) == k:
            break
    return out
