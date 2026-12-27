"""Abuse and safety filtering: blocked terms, applied when the index is built *and* when a query is answered.

Autocomplete puts words in front of people who did not type them, so a
service needs a policy filter: no suggestions that are hateful, sexual,
dangerous, defamatory or private, whatever the query log says. Two places
apply it, for two different reasons:

* **Build time** (:meth:`Blocklist.filter_scores`). The offline build drops
  every blocked query before the tries are made, so the snapshot never holds
  one. This is the cheap, complete pass: it runs once per build over every
  query, and a blocked query cannot leak through a cache or a replica.
* **Query time** (:meth:`Blocklist.filter`). A term blocked *after* the
  build (a takedown request at 3 a.m., a new attack campaign) must disappear
  now, not at the next hourly build. Suggestions that never went through the
  build (the real-time trending layer, a user's own history) also need it.
  The query-time list is small and versioned; the edge cache is purged when
  it changes (see :mod:`autocomplete.edge`).

Terms match **whole words** of the normalised query, as a contiguous run:
the term ``scam`` blocks ``crypto scam alert`` and ``the scam's victims`` but not ``scampi recipe``. A
substring match would block innocent queries (the "Scunthorpe problem"); a
whole-word match keeps the list short and predictable. Real systems add
classifiers, per-country lists and human review on top.

Abuse that is not about words (bots searching one phrase thousands of times
to push it into everyone's suggestions) is handled where the counting
happens: the trending layer counts *distinct users*, not searches (see
:mod:`autocomplete.trending`), and the build's ``min_count`` drops rare strings.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections.abc import Iterable, Mapping

from autocomplete.text import normalize

#: Placeholder policy terms used by the demo, the tests and the load test.
DEFAULT_BLOCKED_TERMS = ("scam", "leaked", "nsfw")


class Blocklist:
    """A versioned set of blocked terms (normalised phrases). Thread-safe."""

    def __init__(self, terms: Iterable[str] = ()) -> None:
        """Start with ``terms``; the version counts changes so caches can tell they are stale."""
        self._terms: set[tuple[str, ...]] = set()
        self._lock = threading.Lock()
        self.version = 0
        for term in terms:
            self.add(term)

    @staticmethod
    def _tokens(term: str) -> tuple[str, ...]:
        tokens = tuple(normalize(term).split())
        if not tokens:
            raise ValueError("a blocked term must contain a letter or digit")
        return tokens

    def add(self, term: str) -> bool:
        """Block ``term``; return False if it was already blocked."""
        tokens = self._tokens(term)
        with self._lock:
            if tokens in self._terms:
                return False
            self._terms.add(tokens)
            self.version += 1
            return True

    def remove(self, term: str) -> bool:
        """Unblock ``term``; return False if it was not blocked."""
        tokens = self._tokens(term)
        with self._lock:
            if tokens not in self._terms:
                return False
            self._terms.discard(tokens)
            self.version += 1
            return True

    def terms(self) -> list[str]:
        """Blocked terms, sorted."""
        with self._lock:
            return sorted(" ".join(t) for t in self._terms)

    def blocks(self, query: str) -> bool:
        """True if some blocked term appears in ``query`` as a run of whole words."""
        # "scam's" is the word "scam" too: each word is compared as typed and without a possessive 's.
        words = [(w, w.removesuffix("'s")) for w in normalize(query).split()]
        with self._lock:
            terms = list(self._terms)
        for term in terms:
            n = len(term)
            if any(all(t in w for t, w in zip(term, words[i:i + n])) for i in range(len(words) - n + 1)):
                return True
        return False

    def filter_scores(self, scores: Mapping[str, int]) -> tuple[dict[str, int], list[str]]:
        """Build time: ``(kept scores, removed queries)``."""
        kept, removed = {}, []
        for query, score in sorted(scores.items()):
            if self.blocks(query):
                removed.append(query)
            else:
                kept[query] = score
        return kept, removed

    def filter(self, queries: Iterable, key=lambda s: s.query) -> tuple[list, int]:
        """Query time: ``(the items whose query is not blocked, how many were dropped)``."""
        kept, dropped = [], 0
        for item in queries:
            if self.blocks(key(item)):
                dropped += 1
            else:
                kept.append(item)
        return kept, dropped

    def __len__(self) -> int:
        with self._lock:
            return len(self._terms)
