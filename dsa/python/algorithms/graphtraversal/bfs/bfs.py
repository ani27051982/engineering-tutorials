"""Breadth-first search on plain graph inputs, built on the tutorial queue.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable

from algorithms.graphutil import Edge, build_adjacency, check_vertex

# BFS deliberately uses the tutorial queue, not collections.deque, so the
# lessons build on each other.
from datastructures.queue import Queue


def bfs(n: int, edges: Iterable[Edge], directed: bool, source: int) -> list[int]:
    """Return the vertices reachable from ``source`` in breadth-first order (nearest first).

    Neighbours are explored in edge insertion order (see
    :func:`algorithms.graphutil.build_adjacency`), so the order is deterministic.

    A vertex is marked *seen* when it is enqueued, not when it is dequeued;
    otherwise it could be enqueued several times.

    Raises:
        ValueError: if ``n`` is negative or an edge is malformed.
        IndexError: if ``source`` or an edge endpoint is not a vertex.

    Complexity: O(V + E) time, O(V + E) space (adjacency lists + queue).
    """
    adjacency = build_adjacency(n, edges, directed)
    check_vertex(n, source)
    seen = [False] * n
    seen[source] = True
    order: list[int] = []
    frontier: Queue[int] = Queue()
    frontier.enqueue(source)
    while not frontier.is_empty():
        u = frontier.dequeue()
        order.append(u)
        for v, _ in adjacency[u]:
            if not seen[v]:
                seen[v] = True
                frontier.enqueue(v)
    return order
