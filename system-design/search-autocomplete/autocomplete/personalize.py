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

Memory is bounded too: at most ``max_users`` histories (the user who has not
searched for the longest time goes first), and a history whose last search is
:data:`FORGET_AFTER_HALF_LIVES` half-lives old is dropped.

Consistency is **read-your-writes** for the user: a search is written to the
user's history before the response to that search is sent, and the next
keystroke of the same user reads it. The latest matching search always takes
the first history slot, whatever its weight, so older favourites cannot push
it out of the budget (here both live in one process; in
production the history store is keyed by user and read from the leader, or
from a replica that has caught up to the user's last write). Nobody else ever
reads it: the HTTP API asks for the user's signed token first (see
:mod:`autocomplete.identity`), and a personalised answer must never be stored
in a shared cache (see :mod:`autocomplete.edge`).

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

#: After ten halvings one search weighs ``1000 >> 10 == 0`` points: nothing worth keeping.
FORGET_AFTER_HALF_LIVES = 10


class UserHistory:
    """Each user's recent searches with a count and the time of the last one. Thread-safe."""

    def __init__(self, clock: Clock, max_per_user: int = 50, half_life_ms: int = WEEK_MS,
                 max_users: int = 100_000) -> None:
        """Keep the ``max_per_user`` most recent distinct searches of the ``max_users`` most recently active users."""
        if max_per_user < 1 or half_life_ms < 1 or max_users < 1:
            raise ValueError("max_per_user, half_life_ms and max_users must be positive")
        self.clock = clock
        self.max_per_user = max_per_user
        self.half_life_ms = half_life_ms
        self.max_users = max_users
        # Least recently active user first; within a user, the oldest search first.
        self._users: OrderedDict[str, OrderedDict[str, tuple[int, int]]] = OrderedDict()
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
            self._users.move_to_end(user)
            self._drop_old_users(now)
        return query

    def _drop_old_users(self, now: int) -> None:
        # Users are in order of their last search, so the ones to drop are at the front.
        while self._users:
            oldest = next(iter(self._users.values()))
            _, last = oldest[next(reversed(oldest))]
            if len(self._users) <= self.max_users and now - last < FORGET_AFTER_HALF_LIVES * self.half_life_ms:
                return
            self._users.popitem(last=False)

    def matches(self, user: str, prefix: str, k: int) -> list[tuple[str, int]]:
        """``user``'s searches that start with ``prefix``, as ``(query, weight)``: the latest first, then by weight.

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
        # ``out`` is oldest search first, so the one the user just made is the last entry.
        return (out[-1:] + sorted(out[:-1], key=lambda qw: (-qw[1], qw[0])))[:k]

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
