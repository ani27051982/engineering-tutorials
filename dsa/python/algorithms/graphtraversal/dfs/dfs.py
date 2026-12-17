"""Depth-first search (recursive pre-order) on plain graph inputs, without recursion.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable

from algorithms.graphutil import Edge, build_adjacency, check_vertex


def dfs(n: int, edges: Iterable[Edge], directed: bool, source: int) -> list[int]:
    """Return the vertices reachable from ``source`` in depth-first pre-order.

    Neighbours are tried in edge insertion order. The textbook version is
    recursive::

        def visit(u):
            seen[u] = True; order.append(u)
            for v, _ in adjacency[u]:
                if not seen[v]: visit(v)

    CPython's recursion limit (~1000) would break that on a long path, so we
    simulate the call stack: each stack entry is the iterator over one vertex's
    remaining neighbours. This produces exactly the recursive order.

    Raises:
        ValueError: if ``n`` is negative or an edge is malformed.
        IndexError: if ``source`` or an edge endpoint is not a vertex.

    Complexity: O(V + E) time, O(V + E) space.
    """
    adjacency = build_adjacency(n, edges, directed)
    check_vertex(n, source)
    seen = [False] * n
    seen[source] = True
    order = [source]
    stack = [iter(adjacency[source])]
    while stack:
        for v, _ in stack[-1]:
            if not seen[v]:
                seen[v] = True
                order.append(v)
                stack.append(iter(adjacency[v]))  # "recursive call" into v
                break
        else:
            stack.pop()  # every neighbour done: "return" from this frame
    return order


def main() -> None:
    """Walk a small graph depth-first, directed and undirected, then a bad source vertex.

    Run from ``dsa/python``::

        python3 -m algorithms.graphtraversal.dfs.dfs
    """
    print("== Depth-first search ==")
    #   0 - 1 - 3
    #   |   |
    #   2 - 4      5 (isolated)
    edges = [[0, 1], [0, 2], [1, 3], [1, 4], [2, 4]]
    # Goes as deep as possible first: 0, 1, 3, back up, 4, 2 (compare BFS: 0, 1, 2, 3, 4).
    print(f"dfs(6, {edges}, undirected, 0) -> {dfs(6, edges, False, 0)}")
    print(f"dfs(6, edges, directed, 0) -> {dfs(6, edges, True, 0)}")
    print(
        f"dfs(6, edges, undirected, 5) -> {dfs(6, edges, False, 5)} "
        "(an isolated vertex reaches only itself)"
    )
    try:
        dfs(6, edges, False, -1)
    except IndexError as error:
        print(f"dfs(6, edges, undirected, -1) -> error: {error}")


if __name__ == "__main__":
    main()
