"""Disjoint-set union (union-find) with union by rank and path compression.

Keeps ``n`` elements ``0..n-1`` partitioned into sets and answers "are ``a``
and ``b`` in the same set?" while sets are merged. Each set is a tree of
``parent`` pointers; its root is the set's *representative*.

Two tricks make it nearly O(1) per operation (O(α(n)) amortised, where the
inverse Ackermann function α is below 5 for any n that fits in memory):

* **union by rank**: hang the shorter tree (smaller ``rank``, an upper bound
  on its height) under the taller one, so trees stay shallow. On a tie the
  FIRST argument's root becomes the parent and its rank grows by one. This
  exact rule decides which root ``find`` returns, and the shared fixtures
  compare roots.
* **path compression**: ``find`` points every node it walks through straight
  at the root. It flattens trees but never changes which node is the root.

Typical uses: Kruskal's minimum spanning tree, connected components of a
growing graph, cycle detection in undirected graphs, grouping equivalent items.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


class DisjointSet:
    """Union-find over ``0..n-1``.

    Invariants: ``parent[r] == r`` exactly for roots; ``rank[r]`` bounds the
    height of the tree rooted at ``r``; ``set_size[r]`` is the size of its set
    (only meaningful at roots); ``count`` is the number of roots.

    Complexity: ``find``, ``union``, ``connected``, ``size_of`` O(α(n))
    amortised; ``count`` O(1); ``groups`` O(n log n).
    """

    def __init__(self, n: int) -> None:
        """Create ``n`` singleton sets ``{0}, {1}, ..., {n-1}``. O(n).

        Raises:
            ValueError: if ``n < 0``.
        """
        if n < 0:
            raise ValueError("element count must be >= 0")
        self._parent = list(range(n))
        self._rank = [0] * n
        self._set_size = [1] * n
        self._count = n

    def _check(self, *elements: int) -> None:
        """Raise ``IndexError`` for an element outside ``0..n-1``."""
        for x in elements:
            if not 0 <= x < len(self._parent):
                raise IndexError(f"element {x} out of range 0..{len(self._parent) - 1}")

    def find(self, x: int) -> int:
        """Return the representative (root) of ``x``'s set, compressing the path. O(α(n)) amortised.

        Two passes, no recursion: find the root, then re-point every node on
        the way at it.

        Raises:
            IndexError: if ``x`` is out of range.
        """
        self._check(x)
        root = x
        while self._parent[root] != root:
            root = self._parent[root]
        while self._parent[x] != root:
            self._parent[x], x = root, self._parent[x]
        return root

    def union(self, a: int, b: int) -> bool:
        """Merge the sets of ``a`` and ``b`` by rank. O(α(n)) amortised.

        Smaller rank goes under larger rank; on a tie ``b``'s root goes under
        ``a``'s root and only then does a rank grow.

        Returns:
            ``True`` if two sets were merged, ``False`` if already together.

        Raises:
            IndexError: if ``a`` or ``b`` is out of range.
        """
        ra, rb = self.find(a), self.find(b)
        if ra == rb:
            return False
        if self._rank[ra] < self._rank[rb]:
            ra, rb = rb, ra  # make `ra` the root that stays on top
        elif self._rank[ra] == self._rank[rb]:
            self._rank[ra] += 1  # tie: the first argument's root wins and grows
        self._parent[rb] = ra
        self._set_size[ra] += self._set_size[rb]
        self._count -= 1
        return True

    def connected(self, a: int, b: int) -> bool:
        """Return ``True`` if ``a`` and ``b`` are in the same set. O(α(n)) amortised.

        Raises:
            IndexError: if ``a`` or ``b`` is out of range.
        """
        return self.find(a) == self.find(b)

    def count(self) -> int:
        """Return the number of disjoint sets. O(1)."""
        return self._count

    def size_of(self, x: int) -> int:
        """Return the size of ``x``'s set. O(α(n)) amortised.

        Raises:
            IndexError: if ``x`` is out of range.
        """
        return self._set_size[self.find(x)]

    def groups(self) -> list[list[int]]:
        """Return every set as an ascending list, sets ordered by their smallest element. O(n log n).

        Visiting elements in increasing order appends each one in order and
        creates each group at its smallest member, so both orders come for free.
        """
        by_root: dict[int, list[int]] = {}
        for x in range(len(self._parent)):
            by_root.setdefault(self.find(x), []).append(x)
        return list(by_root.values())

    def __len__(self) -> int:
        """Support ``len(dsu)``: the number of elements."""
        return len(self._parent)

    def __repr__(self) -> str:
        """Debug view: the groups."""
        return f"DisjointSet({self.groups()!r})"


def main() -> None:
    """Show unions merging sets, connectivity queries and set sizes.

    Run from ``dsa/python``::

        python3 -m datastructures.disjointset.disjoint_set
    """
    print("== Disjoint set (union-find) ==")
    sets = DisjointSet(6)
    print(f"DisjointSet(6) -> {sets.groups()}, count() {sets.count()}")
    for a, b in ((0, 1), (2, 3), (1, 3)):
        print(f"union({a}, {b}) -> {sets.union(a, b)}")
    # 0 and 3 were never joined directly, but 0-1 and 1-3 link them.
    print(f"connected(0, 3) -> {sets.connected(0, 3)}, connected(0, 4) -> {sets.connected(0, 4)}")
    print(f"union(0, 2) -> {sets.union(0, 2)} (already in one set)")
    print(f"groups() -> {sets.groups()}, count() {sets.count()}, size_of(3) {sets.size_of(3)}")
    print(f"find(3) -> {sets.find(3)} (the representative of 3's set)")
    try:
        sets.find(6)
    except IndexError as error:
        print(f"find(6) -> error: {error}")


if __name__ == "__main__":
    main()
