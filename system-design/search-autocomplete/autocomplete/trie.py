"""Example 1: a trie that caches the top-k completions at every node.

A plain trie answers "which stored queries start with ``ca``?" by walking to
the ``ca`` node and then visiting *every* node below it, which for a short
prefix is most of the trie. Autocomplete asks that question on every
keystroke, so each node instead keeps a small sorted list: the ``k`` best
``(score, query)`` pairs in its subtree. A lookup is then a walk of
``len(prefix)`` nodes plus reading one list, whatever the size of the trie.

The price is paid on writes and in memory:

* every node stores up to ``k`` entries (the root's list is the global top k);
* changing one query's score refreshes the list of every node on its path.

The refresh is done bottom-up from the children's lists: a node's top k is
the best k among its own query (if it is one) and its children's top-k lists.
That is correct for score *decreases* and removals too, which is where a
"just insert the new score into each list" shortcut goes wrong: the entry that
should replace a demoted query is not in the list being edited (see
``test_topk_cache_updated_when_score_decreases``).

Ranking is by score, highest first, then by the query text, so equal scores
always come back in the same order. Scores are integers (the aggregator's
decayed counts), so ties are real ties on every machine.

The trie stores already-normalised strings (see :mod:`autocomplete.text`); it
does not normalise again, so it can also be used on its own.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
from collections.abc import Iterable, Iterator


class _Node:
    """One character position. ``top`` holds ``(-score, query)`` so plain tuple order ranks it."""

    __slots__ = ("children", "score", "term", "top")

    def __init__(self) -> None:
        self.children: dict[str, _Node] = {}
        self.score = 0  # > 0 when a query ends here
        self.term: str | None = None
        self.top: list[tuple[int, str]] = []


class Trie:
    """Queries with integer scores; ``top(prefix)`` is O(len(prefix)) thanks to per-node caches."""

    def __init__(self, k: int = 10) -> None:
        """Cache the best ``k`` completions at every node; lookups may ask for at most ``k``."""
        if k < 1:
            raise ValueError("k must be at least 1")
        self.k = k
        self._root = _Node()
        self._size = 0
        self._nodes = 1
        self._frozen = False

    def freeze(self) -> Trie:
        """Refuse every later write: a published index snapshot is immutable (see :mod:`autocomplete.snapshot`)."""
        self._frozen = True
        return self

    @property
    def frozen(self) -> bool:
        """True once :meth:`freeze` was called."""
        return self._frozen

    # -- writes ----------------------------------------------------------------------------
    def set_score(self, term: str, score: int) -> None:
        """Store ``term`` with ``score`` (replacing any old score); a score of 0 removes it."""
        if self._frozen:
            raise RuntimeError("this trie belongs to a published snapshot and is read-only")
        if not term:
            raise ValueError("cannot store an empty query")
        if not isinstance(score, int) or score < 0:
            raise ValueError("scores are non-negative integers")
        path = [self._root]
        node = self._root
        for ch in term:
            child = node.children.get(ch)
            if child is None:
                if score == 0:
                    return  # removing something that was never there
                child = node.children[ch] = _Node()
                self._nodes += 1
            node = child
            path.append(node)
        if node.term is None and score:
            self._size += 1
        elif node.term is not None and not score:
            self._size -= 1
        node.score = score
        node.term = term if score else None
        self._refresh(path, term)

    def add(self, term: str, delta: int = 1) -> int:
        """Add ``delta`` to ``term``'s score (inserting it if new); return the new score."""
        new = max(0, self.score(term) + delta)
        self.set_score(term, new)
        return new

    def remove(self, term: str) -> bool:
        """Delete ``term``; return False if it was not stored.

        The services do not call it: their tries are never edited in place, and
        :mod:`autocomplete.safety` keeps blocked queries out of answers and builds.
        """
        if self.score(term) == 0:
            return False
        self.set_score(term, 0)
        return True

    def _refresh(self, path: list[_Node], term: str) -> None:
        # Bottom-up: each node's list is rebuilt from its own query and its
        # children's (already refreshed) lists. Empty nodes are pruned on the way.
        for depth in range(len(path) - 1, -1, -1):
            node = path[depth]
            if depth and not node.children and node.term is None:
                del path[depth - 1].children[term[depth - 1]]
                self._nodes -= 1
                continue
            candidates: list[tuple[int, str]] = [(-node.score, node.term)] if node.term is not None else []
            for child in node.children.values():
                candidates.extend(child.top)
            node.top = heapq.nsmallest(self.k, candidates)

    # -- reads -------------------------------------------------------------------------------
    def _find(self, prefix: str) -> _Node | None:
        node = self._root
        for ch in prefix:
            node = node.children.get(ch)
            if node is None:
                return None
        return node

    def top(self, prefix: str, k: int | None = None) -> list[tuple[str, int]]:
        """The best ``k`` (default: all cached) completions of ``prefix`` as ``(query, score)``."""
        k = self.k if k is None else k
        if not 1 <= k <= self.k:
            raise ValueError(f"k must be between 1 and the cache size {self.k}")
        node = self._find(prefix)
        if node is None:
            return []
        return [(term, -neg) for neg, term in node.top[:k]]

    def top_with_cost(self, prefix: str, k: int | None = None) -> tuple[list[tuple[str, int]], int]:
        """:meth:`top` plus the number of nodes visited (the walk down the prefix, root included)."""
        return self.top(prefix, k), self._depth_reached(prefix) + 1

    def _depth_reached(self, prefix: str) -> int:
        node, depth = self._root, 0
        for ch in prefix:
            node = node.children.get(ch)
            if node is None:
                break
            depth += 1
        return depth

    def scan(self, prefix: str, k: int | None = None) -> tuple[list[tuple[str, int]], int]:
        """The same answer as :meth:`top` *without* the caches: visit the whole subtree.

        Returns ``(results, nodes_visited)``; this is the cost the caches avoid.
        """
        k = self.k if k is None else k
        node = self._find(prefix)
        visited = self._depth_reached(prefix) + 1
        if node is None:
            return [], visited
        found: list[tuple[int, str]] = []
        stack = [node]
        visited -= 1  # the prefix node is counted again by the scan below
        while stack:
            n = stack.pop()
            visited += 1
            if n.term is not None:
                found.append((-n.score, n.term))
            stack.extend(n.children.values())
        return [(t, -s) for s, t in heapq.nsmallest(k, found)], visited

    def score(self, term: str) -> int:
        """The stored score of ``term``, or 0 if it is not stored."""
        node = self._find(term)
        return node.score if node is not None and node.term is not None else 0

    def has_prefix(self, prefix: str) -> bool:
        """True if some stored query starts with ``prefix``."""
        node = self._find(prefix)
        return node is not None and bool(node.top)

    def items(self) -> Iterator[tuple[str, int]]:
        """Every ``(query, score)`` in alphabetical order."""
        # Explicit stack (no recursion limit on long queries); children pushed in
        # reverse order so they pop in alphabetical order.
        stack = [self._root]
        while stack:
            node = stack.pop()
            if node.term is not None:
                yield node.term, node.score
            stack.extend(node.children[ch] for ch in sorted(node.children, reverse=True))

    def node_strings(self) -> Iterator[str]:
        """The string spelled by every node (used by tests to check fuzzy search by brute force)."""
        stack = [(self._root, "")]
        while stack:
            node, s = stack.pop()
            yield s
            for ch, child in node.children.items():
                stack.append((child, s + ch))

    def stats(self) -> dict:
        """Queries, nodes and cached entries: the memory cost of the per-node caches."""
        cached = 0
        stack = [self._root]
        while stack:
            node = stack.pop()
            cached += len(node.top)
            stack.extend(node.children.values())
        return {"queries": self._size, "nodes": self._nodes, "cached_entries": cached, "k": self.k}

    def __len__(self) -> int:
        return self._size

    def __contains__(self, term: object) -> bool:
        return isinstance(term, str) and self.score(term) > 0

    @classmethod
    def from_scores(cls, scores: dict[str, int] | Iterable[tuple[str, int]], k: int = 10) -> Trie:
        """Build a trie from ``{query: score}`` (zero scores are skipped)."""
        trie = cls(k)
        for term, score in sorted(dict(scores).items()):
            if score:
                trie.set_score(term, score)
        return trie
