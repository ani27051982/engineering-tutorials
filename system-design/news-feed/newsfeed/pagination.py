"""Example 5: cursor-based pagination that stays stable while new posts arrive.

``?offset=20&limit=20`` is the obvious way to page and it is wrong for feeds.
Between page 1 and page 2, five new posts arrive at the top; everything
shifts down by five, so page 2 starts with the last five posts of page 1
again (duplicates). Deletes shift the other way and skip posts.

A *cursor* names a position in the order instead of a count from the top.
Here it holds three integers:

* ``as_of``: the moment page 1 was built. Later pages only consider posts
  made at or before it and score recency against it, so new posts can neither
  push old ones down nor change their scores.
* ``score`` and ``post_id`` of the last item returned. The order is
  ``(score desc, post_id desc)``, a total order, so "everything strictly after
  this pair" is exact even when many posts share a score.

New posts are not lost: the client sees them the next time it loads page 1
(pull to refresh). The cursor is encoded as opaque URL-safe text so clients
do not build their own and the server can change the format later.

The cursor also remembers whether page 1 was ranked by recency alone
(``recency_only``, set when the ranking pipeline fell back because the
feature store was slow). Later pages then use the same ranking, because a
page sequence that mixes two orders repeats or skips posts.

One honest limit: a cursor freezes time, not affinity. If the reader likes a
post's author mid-scroll, that author's other posts move up and can be seen
twice or missed. The same happens when page 1 had the full ranking and the
feature store fails before page 2: that page can only be ranked by recency.
Feeds that need perfect stability store the ranked list per session instead.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import base64
import binascii
from dataclasses import dataclass

from newsfeed.ranking import ScoredPost


@dataclass(frozen=True)
class Cursor:
    """Position after which the next page starts."""

    as_of: int
    score: int
    post_id: int
    recency_only: bool = False

    def encode(self) -> str:
        """Opaque, URL-safe text form (unchanged from the 3-field format when ranking was full)."""
        raw = f"{self.as_of}:{self.score}:{self.post_id}" + (":r" if self.recency_only else "")
        return base64.urlsafe_b64encode(raw.encode()).decode().rstrip("=")

    @classmethod
    def decode(cls, text: str) -> Cursor:
        """Parse :meth:`encode` output; raise ``ValueError`` on anything else."""
        try:
            raw = base64.urlsafe_b64decode(text + "=" * (-len(text) % 4)).decode()
            parts = raw.split(":")
            recency_only = len(parts) == 4
            if recency_only and parts.pop() != "r":
                raise ValueError("unknown cursor flag")
            as_of, score, post_id = (int(part) for part in parts)
        except (binascii.Error, UnicodeDecodeError, ValueError) as err:
            raise ValueError(f"malformed cursor {text!r}") from err
        if as_of < 0 or score < 0 or post_id < 1:
            raise ValueError(f"malformed cursor {text!r}")
        return cls(as_of, score, post_id, recency_only)

    def precedes(self, item: ScoredPost) -> bool:
        """True if ``item`` comes strictly after this cursor in feed order."""
        return (-item.score, -item.post.post_id) > (-self.score, -self.post_id)


@dataclass(frozen=True)
class Page:
    """One page of a feed."""

    items: list[ScoredPost]
    next_cursor: str | None  # None on the last page
    as_of: int
    ranking: str = "full"  # or "recency_fallback" when the ranker was degraded

    def as_dict(self) -> dict:
        """JSON-friendly form."""
        return {"items": [i.as_dict() for i in self.items], "next_cursor": self.next_cursor, "as_of": self.as_of,
                "ranking": self.ranking}


def cursor_page(ranked: list[ScoredPost], limit: int, after: Cursor | None, as_of: int,
                recency_only: bool = False) -> Page:
    """Take the page after ``after`` from a list already ranked at ``as_of``.

    ``ranked`` must be sorted by :meth:`ScoredPost.sort_key` and contain only
    posts made at or before ``as_of`` (the service filters by time first).
    """
    if limit < 1:
        raise ValueError("limit must be at least 1")
    items = ranked if after is None else [r for r in ranked if after.precedes(r)]
    page = items[:limit]
    more = len(items) > limit
    nxt = Cursor(as_of, page[-1].score, page[-1].post.post_id, recency_only).encode() if page and more else None
    return Page(page, nxt, as_of, "recency_fallback" if recency_only else "full")


def offset_page(ranked: list[ScoredPost], limit: int, offset: int) -> list[ScoredPost]:
    """The naive alternative, kept only to show (in tests and the README) why it breaks."""
    if limit < 1 or offset < 0:
        raise ValueError("limit must be >= 1 and offset >= 0")
    return ranked[offset : offset + limit]
