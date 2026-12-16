"""A small weighted graph on vertices ``0..n-1`` with four classic algorithms.

Representation: adjacency lists. ``self._adj[u]`` is a list of ``(v, weight)``
pairs in the order the edges were added. That order matters: BFS and DFS visit
neighbours in adjacency order, so the traversal output is deterministic and
matches the shared fixtures in every language.
"""

from __future__ import annotations

import heapq

# BFS and Kahn's algorithm deliberately use the tutorial queue, not collections.deque,
# so the lessons build on each other.
from datastructures.queue import Queue


class Graph:
    """Directed or undirected weighted graph with ``n`` vertices numbered ``0..n-1``.

    An undirected edge ``u - v`` is stored as two directed entries, appended to
    ``adj[u]`` and ``adj[v]`` at the moment the edge is added.

    Space: O(V + E).
    """

    def __init__(self, n: int, directed: bool = False) -> None:
        """Create a graph with ``n`` vertices and no edges.

        Raises:
            ValueError: if ``n`` is negative.
        """
        if n < 0:
            raise ValueError("vertex count must be non-negative")
        self._n = n
        self._directed = directed
        self._adj: list[list[tuple[int, int]]] = [[] for _ in range(n)]

    @property
    def vertex_count(self) -> int:
        """Number of vertices."""
        return self._n

    @property
    def directed(self) -> bool:
        """``True`` for a directed graph."""
        return self._directed

    def add_edge(self, u: int, v: int, weight: int = 1) -> None:
        """Add an edge ``u -> v`` (and ``v -> u`` when undirected). O(1).

        Raises:
            IndexError: if ``u`` or ``v`` is not a vertex.
        """
        self._check_vertex(u)
        self._check_vertex(v)
        self._adj[u].append((v, weight))
        if not self._directed:
            self._adj[v].append((u, weight))

    def neighbors(self, u: int) -> list[tuple[int, int]]:
        """Return a copy of ``u``'s ``(neighbour, weight)`` list in insertion order."""
        self._check_vertex(u)
        return list(self._adj[u])

    def bfs(self, source: int) -> list[int]:
        """Breadth-first search: vertices in the order they are reached, nearest first.

        A vertex is marked *seen* when it is enqueued, not when it is dequeued;
        otherwise it could be enqueued several times.

        Complexity: O(V + E) time, O(V) space.
        """
        self._check_vertex(source)
        seen = [False] * self._n
        seen[source] = True
        order: list[int] = []
        frontier: Queue[int] = Queue()
        frontier.enqueue(source)
        while not frontier.is_empty():
            u = frontier.dequeue()
            order.append(u)
            for v, _ in self._adj[u]:
                if not seen[v]:
                    seen[v] = True
                    frontier.enqueue(v)
        return order

    def dfs(self, source: int) -> list[int]:
        """Depth-first search: pre-order, neighbours tried in adjacency order.

        The textbook version is recursive::

            def visit(u):
                seen[u] = True; order.append(u)
                for v, _ in adj[u]:
                    if not seen[v]: visit(v)

        CPython's recursion limit (~1000) would break that on a long path, so we
        simulate the call stack: each stack entry is a vertex plus an iterator
        over its remaining neighbours. This produces exactly the recursive order.

        Complexity: O(V + E) time, O(V) space.
        """
        self._check_vertex(source)
        seen = [False] * self._n
        seen[source] = True
        order = [source]
        stack = [iter(self._adj[source])]
        while stack:
            for v, _ in stack[-1]:
                if not seen[v]:
                    seen[v] = True
                    order.append(v)
                    stack.append(iter(self._adj[v]))  # "recursive call" into v
                    break
            else:
                stack.pop()  # every neighbour done: "return" from this frame
        return order

    def dijkstra(self, source: int) -> list[int]:
        """Shortest-path distances from ``source``; ``-1`` marks unreachable vertices.

        Uses a binary min-heap (:mod:`heapq`) with *lazy deletion*: instead of
        decreasing a key inside the heap we push a new entry and skip stale ones
        when they are popped.

        Raises:
            ValueError: if any edge weight is negative (Dijkstra's greedy choice
                is only correct for non-negative weights; use Bellman-Ford).

        Complexity: O((V + E) log V) time, O(V + E) space.
        """
        self._check_vertex(source)
        if any(w < 0 for edges in self._adj for _, w in edges):
            raise ValueError("dijkstra requires non-negative edge weights")
        dist: list[int | None] = [None] * self._n
        dist[source] = 0
        heap: list[tuple[int, int]] = [(0, source)]
        while heap:
            d, u = heapq.heappop(heap)
            if d != dist[u]:
                continue  # stale entry: a shorter path to u was already settled
            for v, w in self._adj[u]:
                candidate = d + w
                current = dist[v]
                if current is None or candidate < current:
                    dist[v] = candidate
                    heapq.heappush(heap, (candidate, v))
        return [-1 if d is None else d for d in dist]

    def topological_sort(self) -> list[int]:
        """Kahn's algorithm. Returns a topological order, or ``[]`` if there is a cycle.

        The queue is seeded with every zero in-degree vertex in ascending id and
        processed FIFO, which makes the answer unique and comparable across
        languages. If some vertices never reach in-degree 0 they sit on a cycle.

        Raises:
            ValueError: if the graph is undirected (no topological order exists).

        Complexity: O(V + E) time, O(V) space.
        """
        if not self._directed:
            raise ValueError("topological sort needs a directed graph")
        indegree = [0] * self._n
        for edges in self._adj:
            for v, _ in edges:
                indegree[v] += 1
        ready: Queue[int] = Queue()
        for u in range(self._n):
            if indegree[u] == 0:
                ready.enqueue(u)
        order: list[int] = []
        while not ready.is_empty():
            u = ready.dequeue()
            order.append(u)
            for v, _ in self._adj[u]:
                indegree[v] -= 1
                if indegree[v] == 0:
                    ready.enqueue(v)
        return order if len(order) == self._n else []

    def _check_vertex(self, u: int) -> None:
        if not 0 <= u < self._n:
            raise IndexError(f"vertex {u} out of range [0, {self._n})")
