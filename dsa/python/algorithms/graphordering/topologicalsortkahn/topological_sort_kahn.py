"""Topological sort with Kahn's algorithm on plain graph inputs.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable

from algorithms.graphutil import Edge, build_adjacency

# Kahn's algorithm uses the tutorial queue so the lessons build on each other.
from datastructures.queue import Queue


def topological_sort_kahn(n: int, edges: Iterable[Edge]) -> list[int]:
    """Return a topological order of the DIRECTED graph, or ``[]`` if it has a cycle.

    Every edge ``[u, v]`` means "``u`` must come before ``v``", so the graph is
    always treated as directed (an undirected edge would be a 2-cycle). Weights,
    if present, are ignored.

    The queue is seeded with every zero in-degree vertex in ascending id and
    processed FIFO, which makes the answer unique and comparable across
    languages. If some vertices never reach in-degree 0 they sit on a cycle.

    Raises:
        ValueError: if ``n`` is negative or an edge is malformed.
        IndexError: if an edge endpoint is not a vertex.

    Complexity: O(V + E) time, O(V + E) space.
    """
    adjacency = build_adjacency(n, edges, directed=True)
    indegree = [0] * n
    for neighbours in adjacency:
        for v, _ in neighbours:
            indegree[v] += 1
    ready: Queue[int] = Queue()
    for u in range(n):
        if indegree[u] == 0:
            ready.enqueue(u)
    order: list[int] = []
    while not ready.is_empty():
        u = ready.dequeue()
        order.append(u)
        for v, _ in adjacency[u]:
            indegree[v] -= 1
            if indegree[v] == 0:
                ready.enqueue(v)
    return order if len(order) == n else []
