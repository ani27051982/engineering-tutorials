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


def main() -> None:
    """Walk a small graph breadth-first, directed and undirected, then a bad source vertex.

    Run from ``dsa/python``::

        python3 -m algorithms.graphtraversal.bfs.bfs
    """
    print("== Breadth-first search ==")
    #   0 - 1 - 3
    #   |   |
    #   2 - 4      5 (isolated)
    edges = [[0, 1], [0, 2], [1, 3], [1, 4], [2, 4]]
    # Neighbours are visited in edge order, level by level: distance 1 first, then distance 2.
    print(f"bfs(6, {edges}, undirected, 0) -> {bfs(6, edges, False, 0)}")
    print(
        f"bfs(6, edges, directed, 1) -> {bfs(6, edges, True, 1)} (only 1 -> 3 and 1 -> 4 can be followed)"
    )
    print(
        f"bfs(6, edges, undirected, 5) -> {bfs(6, edges, False, 5)} "
        "(an isolated vertex reaches only itself)"
    )
    try:
        bfs(6, edges, False, 9)
    except IndexError as error:
        print(f"bfs(6, edges, undirected, 9) -> error: {error}")


if __name__ == "__main__":
    main()
