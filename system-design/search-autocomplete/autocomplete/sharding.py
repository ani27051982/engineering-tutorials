"""Example 5: sharding the trie by prefix ranges, with a router.

One trie of every popular query (and its per-node caches) eventually stops
fitting one machine, or one machine cannot serve every keystroke. The trie
is split by **ranges of the query string**: shard ``i`` owns the queries
``q`` with ``boundaries[i] <= q < boundaries[i + 1]`` (``boundaries[0]`` is
``""``, the last range is open-ended). Ranges, not hashes, because a prefix
lookup needs *all* queries that start with the prefix, and those are one
contiguous range of strings: hashing would scatter them over every shard.

The router turns a prefix into the shards whose range can contain a query
starting with it:

* a prefix inside one range (``"wea"`` when a shard holds ``"t"`` to ``"z"``)
  goes to **one** shard;
* a short prefix that straddles a boundary (``"s"`` when a boundary is
  ``"sp"``) goes to every overlapping shard and the answers are merged
  (scatter-gather); the empty prefix goes everywhere;
* a typo-tolerant lookup goes to every shard, because one edit can change
  the first letter (``"veather"`` -> ``"weather"``).

Where the boundaries go decides the load. Splitting the alphabet into equal
letter ranges is simple but uneven: far more queries start with ``s`` or
``c`` than with ``x`` or ``q``. :func:`balanced_boundaries` instead cuts the
sorted queries where the cumulative search volume crosses each ``1/n``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import threading
from collections.abc import Iterable

from autocomplete.suggest import Suggester, Suggestion, merge_ranked
from autocomplete.text import normalize_prefix
from autocomplete.trie import Trie


def prefix_overlaps(prefix: str, lo: str, hi: str | None) -> bool:
    """True if some string starting with ``prefix`` lies in ``[lo, hi)`` (``hi=None``: no upper end).

    Strings starting with ``prefix`` are all ``>= prefix``, so ``prefix < hi``
    is needed. If ``lo <= prefix`` that is enough (``prefix`` itself is in the
    range). If ``lo > prefix``, the range is reachable only when ``lo`` itself
    starts with ``prefix``; otherwise ``lo`` differs from ``prefix`` at a
    position inside the prefix, with a larger character, and every string
    starting with ``prefix`` is smaller than ``lo``.
    """
    return (hi is None or prefix < hi) and (lo <= prefix or lo.startswith(prefix))


class ShardNode:
    """One autocomplete server: a trie of the queries in its range, and a request counter."""

    def __init__(self, name: str, lo: str, hi: str | None, k: int, fuzzy_penalty: int) -> None:
        """Own the queries in ``[lo, hi)``."""
        self.name = name
        self.lo = lo
        self.hi = hi
        self.trie = Trie(k)
        self.suggester = Suggester(self.trie, fuzzy_penalty)
        self.requests = 0
        self._lock = threading.Lock()

    def owns(self, query: str) -> bool:
        """True if ``query`` belongs to this shard's range."""
        return self.lo <= query and (self.hi is None or query < self.hi)

    def suggest(self, prefix: str, k: int, fuzzy: bool) -> list[Suggestion]:
        """Answer one routed request."""
        with self._lock:
            self.requests += 1
        return self.suggester.suggest(prefix, k, fuzzy)

    def describe(self) -> dict:
        """Range, size and load, for ``GET /shards``."""
        return {"name": self.name, "range": [self.lo, self.hi], "queries": len(self.trie),
                "requests": self.requests}


class PrefixRangeRouter:
    """Routes prefixes to range shards and merges their answers."""

    def __init__(self, boundaries: list[str], k: int = 10, fuzzy_penalty: int = 4) -> None:
        """``boundaries`` are the sorted lower ends of each shard's range, starting with ``""``."""
        if not boundaries or boundaries[0] != "":
            raise ValueError('the first boundary must be "" so every query has a shard')
        if any(a >= b for a, b in zip(boundaries, boundaries[1:])):
            raise ValueError("boundaries must be strictly increasing")
        self.boundaries = list(boundaries)
        self.k = k
        uppers = [*boundaries[1:], None]
        self.shards = [ShardNode(f"shard-{i}", lo, hi, k, fuzzy_penalty)
                       for i, (lo, hi) in enumerate(zip(boundaries, uppers))]

    def shard_for_query(self, query: str) -> int:
        """Index of the shard that stores ``query``."""
        return bisect.bisect_right(self.boundaries, query) - 1

    def shards_for_prefix(self, prefix: str, fuzzy: bool = False) -> list[int]:
        """Shards that may hold completions of ``prefix`` (all of them for a fuzzy lookup)."""
        if fuzzy:
            return list(range(len(self.shards)))
        return [i for i, s in enumerate(self.shards) if prefix_overlaps(prefix, s.lo, s.hi)]

    def load(self, scores: dict[str, int]) -> None:
        """Put every scored query on its shard."""
        for query, score in sorted(scores.items()):
            if score:
                self.shards[self.shard_for_query(query)].trie.set_score(query, score)

    def suggest(self, prefix: str, k: int = 5, fuzzy: bool = True) -> tuple[list[Suggestion], list[int]]:
        """Ranked suggestions and the shards that were asked."""
        p = normalize_prefix(prefix)
        # Fuzzy fan-out is only worth it when the shard would actually correct.
        wants_fuzzy = fuzzy and len(p) >= self.shards[0].suggester.min_fuzzy_length
        targets = self.shards_for_prefix(p, wants_fuzzy)
        answers = [self.shards[i].suggest(p, k, fuzzy) for i in targets]
        return merge_ranked(answers, k), targets

    def describe(self) -> list[dict]:
        """Every shard's range, size and load."""
        return [s.describe() for s in self.shards]


def equal_letter_boundaries(n: int, alphabet: str = "abcdefghijklmnopqrstuvwxyz") -> list[str]:
    """Split the alphabet into ``n`` ranges of (nearly) equal numbers of letters."""
    if not 1 <= n <= len(alphabet):
        raise ValueError("between 1 and len(alphabet) shards")
    return [""] + [alphabet[len(alphabet) * i // n] for i in range(1, n)]


def balanced_boundaries(weights: dict[str, int] | Iterable[tuple[str, int]], n: int) -> list[str]:
    """Boundaries that give each of ``n`` shards about ``1/n`` of the total weight.

    Walk the queries in sorted order and cut before the query at which the
    running total reaches ``i/n`` of the whole. The boundary is the shortest
    prefix of that query that still sorts after the query before it, so
    boundaries stay short and readable (``"sp"`` rather than ``"speed test"``).
    """
    items = sorted((q, w) for q, w in dict(weights).items() if w > 0)
    if n < 1:
        raise ValueError("n must be positive")
    if len(items) < n:
        raise ValueError("need at least as many weighted queries as shards")
    total = sum(w for _, w in items)
    cumulative = [0]
    for _, w in items:
        cumulative.append(cumulative[-1] + w)
    boundaries = [""]
    lo = 1
    for i in range(1, n):
        # Cut before the first query where the running total reaches i/n, but
        # leave at least one query for each shard still to come: one dominant
        # query must not produce the same boundary twice.
        hi = len(items) - (n - i)
        idx = next((j for j in range(lo, hi + 1) if cumulative[j] * n >= total * i), hi)
        query, prev = items[idx][0], items[idx - 1][0]
        boundaries.append(next(query[:j] for j in range(1, len(query) + 1) if query[:j] > prev))
        lo = idx + 1
    return boundaries


def shard_loads(router: PrefixRangeRouter, prefixes: Iterable[str], fuzzy: bool = False) -> dict:
    """Route a stream of keystroke prefixes (without answering them) and count requests per shard.

    ``fuzzy=False`` counts exact lookups. ``fuzzy=True`` counts what the router
    really sends when typo search is on: every shard, for prefixes long enough
    to be corrected.
    """
    min_fuzzy = router.shards[0].suggester.min_fuzzy_length
    per_shard = [0] * len(router.shards)
    requests = fanned_out = 0
    for p in prefixes:
        prefix = normalize_prefix(p)
        targets = router.shards_for_prefix(prefix, fuzzy and len(prefix) >= min_fuzzy)
        requests += 1
        fanned_out += len(targets) > 1
        for t in targets:
            per_shard[t] += 1
    return {"requests": requests, "per_shard": per_shard, "fanned_out": fanned_out,
            "max_over_mean_x100": max(per_shard) * 100 * len(per_shard) // max(1, sum(per_shard))}
