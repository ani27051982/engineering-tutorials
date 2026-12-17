"""Example 4: ranking a feed with an integer score from recency and affinity.

A purely chronological feed buries a close friend's post under fifty posts
from accounts the reader barely looks at. Ranked feeds mix two signals:

* **recency**: newer is better, decaying to nothing after ``horizon_minutes``;
* **affinity**: how much this reader interacts with this author (likes,
  replies), capped so one obsession cannot dominate the feed.

::

    age_minutes = (as_of - created_at) // 60_000
    recency     = max(0, horizon_minutes - age_minutes)
    affinity    = min(max_affinity, interactions(reader, author))
    score       = recency + affinity_weight * affinity

With the defaults (24 h horizon, weight 60) one point of affinity is worth one
hour of freshness. The score is an integer on purpose: equal scores are then
truly equal on every machine, and ties are broken by ``post_id`` (newer
first), so the order is total and a pagination cursor can point into it.

Production rankers (EdgeRank in Facebook's early days, machine-learned models
since) use many more signals, but the shape is the same: features in, one
number out, sort by it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass

from newsfeed.model import Post

MINUTE_MS = 60_000


class AffinityStore:
    """Interaction counts between a reader and an author (reader -> author -> count)."""

    def __init__(self) -> None:
        """Start with no interactions."""
        self._counts: dict[str, dict[str, int]] = {}

    def record(self, reader: str, author: str, weight: int = 1) -> int:
        """Add ``weight`` interactions (a like is 1, a reply might be 3); return the new count."""
        if weight < 1:
            raise ValueError("weight must be a positive integer")
        per_reader = self._counts.setdefault(reader, {})
        per_reader[author] = per_reader.get(author, 0) + weight
        return per_reader[author]

    def interactions(self, reader: str, author: str) -> int:
        """Raw interaction count (0 if none)."""
        return self._counts.get(reader, {}).get(author, 0)


@dataclass(frozen=True)
class ScoredPost:
    """A post with its score and the two parts the score was built from."""

    post: Post
    score: int
    recency: int
    affinity: int

    def sort_key(self) -> tuple[int, int]:
        """Descending order key: higher score first, then newer post first."""
        return (-self.score, -self.post.post_id)

    def as_dict(self) -> dict:
        """JSON-friendly form."""
        return {**self.post.as_dict(), "score": self.score, "recency": self.recency, "affinity": self.affinity}


class FeedRanker:
    """Scores and sorts feed candidates for one reader at one moment ``as_of``."""

    def __init__(
        self,
        affinity: AffinityStore | None = None,
        affinity_weight: int = 60,
        horizon_minutes: int = 1_440,
        max_affinity: int = 10,
    ) -> None:
        """See the module docstring for what each parameter means."""
        if affinity_weight < 0 or horizon_minutes < 1 or max_affinity < 0:
            raise ValueError("weights must be non-negative and the horizon at least one minute")
        self.affinity = affinity or AffinityStore()
        self.affinity_weight = affinity_weight
        self.horizon_minutes = horizon_minutes
        self.max_affinity = max_affinity

    def score(self, reader: str, post: Post, as_of: int, features: dict[str, int] | None = None) -> ScoredPost:
        """Score one post for ``reader`` as seen at time ``as_of``.

        ``features`` (author -> interactions) replaces the affinity lookup
        when the caller already fetched them (the ranking pipeline does, with
        a timeout); an author missing from it has affinity 0.
        """
        # A post from the future (clock skew between servers) counts as brand new, not as negative age.
        age_minutes = max(0, (as_of - post.created_at) // MINUTE_MS)
        recency = max(0, self.horizon_minutes - age_minutes)
        raw = self.affinity.interactions(reader, post.author) if features is None else features.get(post.author, 0)
        affinity = min(self.max_affinity, raw)
        return ScoredPost(post, recency + self.affinity_weight * affinity, recency, affinity)

    def rank(self, reader: str, posts: list[Post], as_of: int,
             features: dict[str, int] | None = None) -> list[ScoredPost]:
        """All ``posts`` scored and sorted, best first. ``features={}`` ranks by recency alone."""
        return sorted((self.score(reader, p, as_of, features) for p in posts), key=ScoredPost.sort_key)
