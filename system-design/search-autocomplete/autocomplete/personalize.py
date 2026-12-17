"""Personalisation: a user's own recent searches, blended with the global suggestions under a budget.

Someone who searched ``weather radar`` yesterday probably wants it again
after typing ``w``, even if millions of others want ``weather``. Search
engines show such history entries first (often in a different colour). Two
limits keep this useful rather than creepy or self-reinforcing:

* **A budget**: at most ``budget`` of the ``k`` slots come from history
  (two of five here), so the box still shows what everyone searches, and one
  odd search cannot take over a user's suggestions.
* **Recency decay**: a history entry's weight halves every ``half_life_ms``
  (a week by default) and only the newest ``max_per_user`` entries are kept.

Consistency is **read-your-writes** for the user: a search is written to the
user's history before the response to that search is sent, and the next
keystroke of the same user reads it (here both live in one process; in
production the history store is keyed by user and read from the leader, or
from a replica that has caught up to the user's last write). Nobody else ever
reads it, which is also why a personalised answer must never be stored in a
shared cache (see :mod:`autocomplete.edge`).

History entries pass the query-time blocklist like every other source.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections import OrderedDict

from autocomplete.aggregation import SCALE
from autocomplete.clock import Clock
from autocomplete.text import normalize

WEEK_MS = 7 * 24 * 60 * 60 * 1_000


class UserHistory:
    """Each user's recent searches with a count and the time of the last one. Thread-safe."""

    def __init__(self, clock: Clock, max_per_user: int = 50, half_life_ms: int = WEEK_MS) -> None:
        """Keep the ``max_per_user`` most recent distinct searches per user."""
        if max_per_user < 1 or half_life_ms < 1:
            raise ValueError("max_per_user and half_life_ms must be positive")
        self.clock = clock
        self.max_per_user = max_per_user
        self.half_life_ms = half_life_ms
        self._users: dict[str, OrderedDict[str, tuple[int, int]]] = {}
        self._lock = threading.Lock()

    def record(self, user: str, raw_query: str) -> str | None:
        """Add one search to ``user``'s history; return the normalised query (None if empty)."""
        query = normalize(raw_query)
        if not query or not user:
            return None
        now = self.clock.now_ms()
        with self._lock:
            hist = self._users.setdefault(user, OrderedDict())
            count, _ = hist.pop(query, (0, 0))
            hist[query] = (count + 1, now)  # most recent last
            while len(hist) > self.max_per_user:
                hist.popitem(last=False)
        return query

    def matches(self, user: str, prefix: str, k: int) -> list[tuple[str, int]]:
        """``user``'s searches that start with ``prefix``, as ``(query, weight)``, best first.

        Weight = count x SCALE, halved for every ``half_life_ms`` since the last
        search (integer arithmetic, like the global scores).
        """
        now = self.clock.now_ms()
        with self._lock:
            items = list(self._users.get(user, {}).items())
        out = []
        for query, (count, last) in items:
            if query.startswith(prefix):
                halvings = max(0, now - last) // self.half_life_ms
                out.append((query, count * SCALE >> min(halvings, 62)))
        return sorted(out, key=lambda qw: (-qw[1], qw[0]))[:k]

    def forget(self, user: str) -> bool:
        """Delete a user's history (the "clear my history" button); False if there was none."""
        with self._lock:
            return self._users.pop(user, None) is not None

    def __len__(self) -> int:
        with self._lock:
            return len(self._users)


def blend_history(rows: list[dict], history: list[tuple[str, int]], k: int, budget: int,
                  prefix: str = "") -> list[dict]:
    """Up to ``budget`` history entries first, then the global ``rows`` (without duplicates), cut to ``k``.

    A history entry keeps the global score when the query is also a global
    suggestion (the score shown is the index's, the position is the user's).
    """
    if budget < 0:
        raise ValueError("budget must not be negative")
    by_query = {r["query"]: r for r in rows}
    out = []
    for query, weight in history[:budget]:
        base = by_query.get(query)
        out.append({"query": query, "score": base["score"] if base else weight, "fuzzy": False,
                    "matched_prefix": prefix, "source": "history"})
    taken = {r["query"] for r in out}
    out.extend(dict(r) for r in rows if r["query"] not in taken)
    return out[:k]
