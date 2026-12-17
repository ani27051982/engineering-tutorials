"""Dijkstra's single-source shortest paths on plain graph inputs, with a binary heap.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
from collections.abc import Iterable

from algorithms.graphutil import Edge, build_adjacency, check_vertex


def dijkstra(n: int, edges: Iterable[Edge], directed: bool, source: int) -> list[int]:
    """Return the shortest distance from ``source`` to every vertex; ``-1`` marks unreachable ones.

    Edges are ``[u, v]`` (weight 1) or ``[u, v, w]``. Uses a binary min-heap
    (:mod:`heapq`) with *lazy deletion*: instead of decreasing a key inside the
    heap we push a new entry and skip stale ones when they are popped.

    Invariant: when ``(d, u)`` is popped and ``d == dist[u]``, ``d`` is final,
    because every other path to ``u`` leaves the settled set through an edge
    whose weight is non-negative.

    Raises:
        ValueError: if ``n`` is negative, an edge is malformed, or any edge
            weight is negative (Dijkstra's greedy choice is only correct for
            non-negative weights; use Bellman-Ford).
        IndexError: if ``source`` or an edge endpoint is not a vertex.

    Complexity: O((V + E) log V) time, O(V + E) space.
    """
    adjacency = build_adjacency(n, edges, directed)
    check_vertex(n, source)
    if any(w < 0 for neighbours in adjacency for _, w in neighbours):
        raise ValueError("dijkstra requires non-negative edge weights")
    dist: list[int | None] = [None] * n
    dist[source] = 0
    heap: list[tuple[int, int]] = [(0, source)]
    while heap:
        d, u = heapq.heappop(heap)
        if d != dist[u]:
            continue  # stale entry: a shorter path to u was already settled
        for v, w in adjacency[u]:
            candidate = d + w
            current = dist[v]
            if current is None or candidate < current:
                dist[v] = candidate
                heapq.heappush(heap, (candidate, v))
    return [-1 if d is None else d for d in dist]
