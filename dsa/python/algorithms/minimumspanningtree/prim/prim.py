"""Prim's minimum spanning forest: grow a tree from a vertex, always adding the cheapest crossing edge.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
from collections.abc import Iterable

from algorithms.graphutil import Edge, build_adjacency


def prim(n: int, edges: Iterable[Edge]) -> list[list[int]]:
    """Return a minimum spanning FOREST as ``[u, v, w]`` edges, ``u`` already in the tree.

    Lazy Prim with a binary min-heap (:mod:`heapq`):

    1. Start a tree at the smallest vertex not yet in the forest (vertex 0 first)
       and push all its edges ``(w, counter, u, v)`` on the heap.
    2. Pop the cheapest edge. If ``v`` is already in the forest the entry is
       stale (``v`` joined through a cheaper edge meanwhile): skip it. Otherwise
       add ``[u, v, w]``, mark ``v``, and push ``v``'s edges to outside vertices.
    3. When the heap runs dry the tree spans its component; go back to step 1,
       so a disconnected graph yields a forest like Kruskal's.

    Invariant: the chosen edges form a minimum spanning tree of the vertices
    marked so far (cut property: the cheapest edge leaving the tree is safe).
    "Lazy" means we never decrease keys inside the heap; we push duplicates and
    discard stale entries, which is why the check in step 2 is essential.

    Edges are undirected; a missing weight is 1; negative weights are fine;
    self-loops are never chosen (their other end is already in the tree). When
    several MSTs exist, which one Prim returns depends on heap tie-breaks; the
    total weight does not.

    Raises:
        ValueError: if ``n`` is negative or an edge is malformed.
        IndexError: if an edge endpoint is not a vertex.

    Complexity: O(E log E) time, O(V + E) space.
    """
    adjacency = build_adjacency(n, edges, directed=False)
    in_tree = [False] * n
    chosen: list[list[int]] = []
    counter = 0  # tie-breaker so the heap never compares beyond the weight and the counter
    for root in range(n):
        if in_tree[root]:
            continue
        in_tree[root] = True
        heap: list[tuple[int, int, int, int]] = []
        for v, w in adjacency[root]:
            heapq.heappush(heap, (w, counter, root, v))
            counter += 1
        while heap:
            w, _, u, v = heapq.heappop(heap)
            if in_tree[v]:
                continue  # stale entry or an edge inside the tree
            in_tree[v] = True
            chosen.append([u, v, w])
            for x, wx in adjacency[v]:
                if not in_tree[x]:
                    heapq.heappush(heap, (wx, counter, v, x))
                    counter += 1
    return chosen


def main() -> None:
    """Grow a minimum spanning tree and forest with Prim, then an out-of-range edge.

    Run from ``dsa/python``::

        python3 -m algorithms.minimumspanningtree.prim.prim
    """
    print("== Prim ==")
    edges = [[0, 1, 4], [0, 2, 3], [1, 2, 1], [1, 3, 2], [2, 3, 4], [3, 4, 2]]
    # Grows one tree from vertex 0, always adding the cheapest edge that leaves it.
    tree = prim(5, edges)
    print(f"prim(5, {edges}) -> {tree} (total weight {sum(w for _, _, w in tree)})")
    # Kruskal finds the same total weight; the edge order differs because Prim grows from one vertex.
    print(
        f"prim(4, [[0, 1, 5], [2, 3, 1]]) -> {prim(4, [[0, 1, 5], [2, 3, 1]])} "
        "(a forest: one tree per component)"
    )
    print(f"prim(1, []) -> {prim(1, [])}")
    try:
        prim(2, [[0, 2, 1]])
    except IndexError as error:
        print(f"prim(2, [[0, 2, 1]]) -> error: {error}")


if __name__ == "__main__":
    main()
