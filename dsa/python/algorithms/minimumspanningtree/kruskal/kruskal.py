"""Kruskal's minimum spanning forest: cheapest edges first, union-find rejects cycles.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable

from algorithms.graphutil import Edge, check_vertex, check_vertex_count

# Kruskal needs a STABLE sort by weight; the merge sort lesson is one.
from algorithms.sorting.mergesort import merge_sort


class UnionFind:
    """Disjoint sets over ``0..n-1`` with union by rank and path compression.

    Invariants: ``parent[x] == x`` exactly for set representatives (roots);
    ``rank[r]`` is an upper bound on the height of the tree under root ``r``.
    Union by rank keeps trees O(log n) high; path compression flattens them on
    every ``find``. Together: amortised O(alpha(n)) per operation, where the
    inverse Ackermann function alpha(n) is at most 4 for any practical n.

    (The full lesson on this structure is ``datastructures/disjointset``.)
    """

    def __init__(self, n: int) -> None:
        """Create ``n`` singleton sets ``{0}, {1}, ..., {n-1}``. O(n)."""
        self.parent = list(range(n))
        self.rank = [0] * n

    def find(self, x: int) -> int:
        """Return the representative of ``x``'s set, compressing the path. Amortised O(alpha(n))."""
        root = x
        while self.parent[root] != root:
            root = self.parent[root]
        while self.parent[x] != root:  # second pass: point every node on the path at the root
            self.parent[x], x = root, self.parent[x]
        return root

    def union(self, a: int, b: int) -> bool:
        """Merge the sets of ``a`` and ``b``; return ``False`` if they were already one set.

        Amortised O(alpha(n)).
        """
        ra, rb = self.find(a), self.find(b)
        if ra == rb:
            return False
        if self.rank[ra] < self.rank[rb]:
            ra, rb = rb, ra
        self.parent[rb] = ra  # attach the lower tree under the higher one
        if self.rank[ra] == self.rank[rb]:
            self.rank[ra] += 1
        return True


def kruskal(n: int, edges: Iterable[Edge]) -> list[list[int]]:
    """Return a minimum spanning FOREST as ``[u, v, w]`` edges, in the order Kruskal accepts them.

    Edges are undirected; a missing weight is 1; negative weights are fine.

    1. Fill in weights and sort the edges by weight with a STABLE sort, so equal
       weights keep their input order (this pins down which of several equally
       cheap edges is chosen, identically in every language).
    2. Walk the sorted edges; accept an edge iff its endpoints are in different
       union-find sets (otherwise it would close a cycle), then merge the sets.
       A self-loop always has both ends in one set, so it is never accepted.

    Why it is correct (cut property): when an edge is accepted, it is the
    cheapest edge leaving its endpoint's current tree, and the cheapest edge
    across any cut belongs to some minimum spanning forest.

    A disconnected graph is not an error: the result has ``n - components``
    edges. Each accepted edge is returned as given (orientation unchanged).

    Raises:
        ValueError: if ``n`` is negative or an edge is malformed.
        IndexError: if an edge endpoint is not a vertex.

    Complexity: O(E log E) time (the sort dominates), O(V + E) space.
    """
    check_vertex_count(n)
    weighted: list[list[int]] = []
    for edge in edges:
        u, v, w = _parse_edge(edge)
        check_vertex(n, u)
        check_vertex(n, v)
        weighted.append([u, v, w])
    sets = UnionFind(n)
    return [edge for edge in merge_sort(weighted, key=_weight) if sets.union(edge[0], edge[1])]


def _weight(edge: list[int]) -> int:
    """Sort key: the weight of ``[u, v, w]``."""
    return edge[2]


def _parse_edge(edge: Edge) -> tuple[int, int, int]:
    """Return ``(u, v, w)`` from ``[u, v]`` (weight 1) or ``[u, v, w]``."""
    if len(edge) == 2:
        return edge[0], edge[1], 1
    if len(edge) == 3:
        return edge[0], edge[1], edge[2]
    raise ValueError(f"edge must be [u, v] or [u, v, w], got {list(edge)!r}")


def main() -> None:
    """Build a minimum spanning tree and forest with Kruskal, show UnionFind, then a malformed edge.

    Run from ``dsa/python``::

        python3 -m algorithms.minimumspanningtree.kruskal.kruskal
    """
    print("== Kruskal ==")
    edges = [[0, 1, 4], [0, 2, 3], [1, 2, 1], [1, 3, 2], [2, 3, 4], [3, 4, 2]]
    # Cheapest edges first; [2, 3, 4] is skipped because 2 and 3 are already connected.
    tree = kruskal(5, edges)
    print(f"kruskal(5, {edges}) -> {tree} (total weight {sum(w for _, _, w in tree)})")
    # A disconnected graph gives a spanning FOREST: one tree per component.
    print(f"kruskal(4, [[0, 1, 5], [2, 3, 1]]) -> {kruskal(4, [[0, 1, 5], [2, 3, 1]])}")
    sets = UnionFind(3)
    print(
        f"UnionFind(3): union(0, 1) -> {sets.union(0, 1)}, union(1, 0) -> {sets.union(1, 0)} "
        "(would close a cycle)"
    )
    try:
        kruskal(2, [[0]])
    except ValueError as error:
        print(f"kruskal(2, [[0]]) -> error: {error}")


if __name__ == "__main__":
    main()
