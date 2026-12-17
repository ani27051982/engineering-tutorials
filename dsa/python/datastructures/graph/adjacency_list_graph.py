"""A simple graph stored as adjacency lists: one list of neighbours per vertex.

Vertices are ``0 .. n-1`` and fixed at construction. The graph is *simple* and
unweighted: no self-loops and no parallel edges. An undirected edge is stored
in both endpoints' lists but counted once.

Adjacency lists use space proportional to V + E, ideal for *sparse* graphs
(most real ones: road maps, social networks, dependency graphs). The price is
that ``has_edge`` must scan a list. Compare ``AdjacencyMatrixGraph``, which
offers the same interface with O(1) ``has_edge`` and O(n^2) space.

Note: this teaching class returns neighbours SORTED. The graph algorithms in
``algorithms/`` build their own adjacency lists (``algorithms/graphutil``) that
keep edge insertion order instead.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


class AdjacencyListGraph:
    """Simple unweighted graph on vertices ``0..n-1`` backed by adjacency lists.

    Invariants: no self-loops; no vertex appears twice in a list; for an
    undirected graph ``v in adj[u]`` exactly when ``u in adj[v]``;
    ``edge_count`` counts each undirected edge once.

    Complexity (deg = degree of the vertex): ``add_edge``, ``remove_edge``,
    ``has_edge`` O(deg); ``neighbors`` O(deg log deg); ``degree`` O(1);
    ``in_degree`` O(V + E); ``edges`` O((V + E) log E); space O(V + E).
    """

    def __init__(self, n: int, directed: bool = False) -> None:
        """Create ``n`` isolated vertices.

        Raises:
            ValueError: if ``n < 0``.
        """
        if n < 0:
            raise ValueError("vertex count must be >= 0")
        self._directed = directed
        self._adj: list[list[int]] = [[] for _ in range(n)]
        self._edge_count = 0

    def _check(self, *vertices: int) -> None:
        """Raise ``IndexError`` for a vertex outside ``0..n-1``."""
        for v in vertices:
            if not 0 <= v < len(self._adj):
                raise IndexError(f"vertex {v} out of range 0..{len(self._adj) - 1}")

    def add_edge(self, u: int, v: int) -> bool:
        """Add the edge ``u -> v`` (both directions if undirected). O(deg(u)).

        Returns:
            ``True`` if added, ``False`` if it already existed (for an undirected
            graph ``add_edge(3, 0)`` after ``add_edge(0, 3)`` is ``False``).

        Raises:
            IndexError: if ``u`` or ``v`` is out of range.
            ValueError: if ``u == v`` (self-loops are not allowed).
        """
        self._check(u, v)
        if u == v:
            raise ValueError("self-loops are not allowed")
        if v in self._adj[u]:
            return False  # parallel edges are not allowed either
        self._adj[u].append(v)
        if not self._directed:
            self._adj[v].append(u)
        self._edge_count += 1
        return True

    def remove_edge(self, u: int, v: int) -> bool:
        """Remove the edge ``u -> v`` (and ``v -> u`` if undirected). O(deg).

        Returns:
            ``True`` if removed, ``False`` if absent.

        Raises:
            IndexError: if ``u`` or ``v`` is out of range.
        """
        self._check(u, v)
        if v not in self._adj[u]:
            return False
        self._adj[u].remove(v)
        if not self._directed:
            self._adj[v].remove(u)  # forgetting this leaves a one-way "undirected" edge
        self._edge_count -= 1
        return True

    def has_edge(self, u: int, v: int) -> bool:
        """Return ``True`` if the edge ``u -> v`` exists. O(deg(u)).

        Raises:
            IndexError: if ``u`` or ``v`` is out of range.
        """
        self._check(u, v)
        return v in self._adj[u]

    def neighbors(self, u: int) -> list[int]:
        """Return the (out-)neighbours of ``u``, ascending. O(deg log deg).

        Raises:
            IndexError: if ``u`` is out of range.
        """
        self._check(u)
        return sorted(self._adj[u])

    def degree(self, u: int) -> int:
        """Return the neighbour count (out-degree if directed). O(1).

        Raises:
            IndexError: if ``u`` is out of range.
        """
        self._check(u)
        return len(self._adj[u])

    def in_degree(self, u: int) -> int:
        """Return the number of edges INTO ``u`` (same as ``degree`` if undirected). O(V + E).

        Lists only record outgoing edges, so a directed in-degree needs a scan of all of them.

        Raises:
            IndexError: if ``u`` is out of range.
        """
        self._check(u)
        if not self._directed:
            return len(self._adj[u])
        return sum(u in targets for targets in self._adj)

    def edges(self) -> list[list[int]]:
        """Return every edge as ``[u, v]``, sorted; an undirected edge once, with ``u < v``. O((V + E) log E)."""
        return sorted([u, v] for u, targets in enumerate(self._adj) for v in targets if self._directed or u < v)

    def vertex_count(self) -> int:
        """Return ``n``. O(1)."""
        return len(self._adj)

    def edge_count(self) -> int:
        """Return the number of edges (undirected edges counted once). O(1)."""
        return self._edge_count

    def is_directed(self) -> bool:
        """Return ``True`` for a directed graph. O(1)."""
        return self._directed

    def __repr__(self) -> str:
        """Debug view: vertex count, direction and edge list."""
        return f"AdjacencyListGraph(n={self.vertex_count()}, directed={self._directed}, edges={self.edges()!r})"
