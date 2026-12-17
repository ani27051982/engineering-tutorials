"""Example 3: ranked prefix suggestions, exact matches blended with corrections.

:class:`Suggester` answers one keystroke against one trie:

1. normalise the prefix the same way the queries were normalised;
2. read the exact completions from the prefix node's cached top k (example 1);
3. if the prefix is long enough, add completions of prefixes one edit away
   (example 4), with their score divided by ``fuzzy_penalty``;
4. merge, keep the best version of each query, rank and cut to ``k``.

The ranking key is ``(-score, fuzzy, query)``: higher (decayed, example 2)
score first; on equal scores an exact match beats a correction; then
alphabetical, so the order is total and identical on every request. A
penalty rather than "exact always first" lets a very popular correction beat
a rare exact match (``"amazn"`` typed by someone who meant ``amazon``, when
the only exact completion is an obscure ``"amazne"``), while a correction
never beats an exact match of similar popularity.

:func:`merge_ranked` is also what the shard router uses to combine the
answers of several shards, so one shard or many give the same order.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable
from dataclasses import asdict, dataclass

from autocomplete.fuzzy import DEFAULT_MIN_LENGTH, prefixes_within_one_edit
from autocomplete.text import normalize_prefix
from autocomplete.trie import Trie


@dataclass(frozen=True)
class Suggestion:
    """One suggested query. ``score`` is the ranking score (after any fuzzy penalty)."""

    query: str
    score: int
    fuzzy: bool = False
    matched_prefix: str = ""

    def sort_key(self) -> tuple[int, bool, str]:
        """Highest score first, exact before fuzzy, then alphabetical."""
        return (-self.score, self.fuzzy, self.query)

    def as_dict(self) -> dict:
        """JSON-friendly form."""
        return asdict(self)


def merge_ranked(lists: Iterable[Iterable[Suggestion]], k: int) -> list[Suggestion]:
    """Best ``k`` suggestions from several lists; a query found twice keeps its best entry."""
    best: dict[str, Suggestion] = {}
    for lst in lists:
        for s in lst:
            if s.query not in best or s.sort_key() < best[s.query].sort_key():
                best[s.query] = s
    return sorted(best.values(), key=Suggestion.sort_key)[:k]


class Suggester:
    """Exact and typo-tolerant suggestions from one trie."""

    def __init__(self, trie: Trie, fuzzy_penalty: int = 4, min_fuzzy_length: int = DEFAULT_MIN_LENGTH) -> None:
        """Fuzzy scores are divided by ``fuzzy_penalty``; prefixes shorter than ``min_fuzzy_length`` are not corrected."""
        if fuzzy_penalty < 1 or min_fuzzy_length < 1:
            raise ValueError("fuzzy_penalty and min_fuzzy_length must be at least 1")
        self.trie = trie
        self.fuzzy_penalty = fuzzy_penalty
        self.min_fuzzy_length = min_fuzzy_length

    def suggest(self, prefix: str, k: int = 5, fuzzy: bool = True) -> list[Suggestion]:
        """Up to ``k`` ranked suggestions for what the user has typed so far."""
        p = normalize_prefix(prefix)
        exact = [Suggestion(q, s, False, p) for q, s in self.trie.top(p, k)]
        if not fuzzy or len(p) < self.min_fuzzy_length:
            return exact
        near, _ = prefixes_within_one_edit(self.trie, p)
        corrected = [
            Suggestion(q, s // self.fuzzy_penalty, True, other)
            for other, edits in near.items() if edits
            for q, s in self.trie.top(other, k)
            if s // self.fuzzy_penalty  # a correction worth 0 points is noise, not a suggestion
        ]
        # A corrected prefix can lead to a query that is also an exact
        # completion; merge_ranked keeps the exact (unpenalised) entry.
        return merge_ranked([exact, corrected], k)
