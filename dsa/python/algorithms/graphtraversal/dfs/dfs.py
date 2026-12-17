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
