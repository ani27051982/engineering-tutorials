"""A simple graph stored as an n x n adjacency matrix of booleans.

``matrix[u][v]`` is ``True`` when the edge ``u -> v`` exists; an undirected edge
sets both ``matrix[u][v]`` and ``matrix[v][u]``. Checking or changing one edge
is a single array access (O(1)), but the matrix always takes n^2 cells, even
for a graph with no edges, and listing a vertex's neighbours scans a whole row.
Use it for small or *dense* graphs (E close to V^2), or when ``has_edge`` is
the hot operation.

A boolean cell cannot hold two parallel edges, and a self-loop would sit on the
diagonal, so the graph is simple by construction; both are refused, exactly as
in ``AdjacencyListGraph``, which has the same interface.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


class AdjacencyMatrixGraph:
    """Simple unweighted graph on vertices ``0..n-1`` backed by an adjacency matrix.

    Invariants: the diagonal is all ``False``; for an undirected graph the
    matrix is symmetric; ``edge_count`` counts each undirected edge once.

    Complexity: ``add_edge``, ``remove_edge``, ``has_edge`` O(1); ``neighbors``,
    ``degree``, ``in_degree`` O(n); ``edges`` O(n^2); space O(n^2).
    """

    def __init__(self, n: int, directed: bool = False) -> None:
        """Create ``n`` isolated vertices (an all-``False`` n x n matrix). O(n^2).

        Raises:
            ValueError: if ``n < 0``.
        """
        if n < 0:
            raise ValueError("vertex count must be >= 0")
        self._directed = directed
        self._matrix: list[list[bool]] = [[False] * n for _ in range(n)]
        self._edge_count = 0

    def _check(self, *vertices: int) -> None:
        """Raise ``IndexError`` for a vertex outside ``0..n-1``."""
        for v in vertices:
            if not 0 <= v < len(self._matrix):
                raise IndexError(f"vertex {v} out of range 0..{len(self._matrix) - 1}")

    def add_edge(self, u: int, v: int) -> bool:
        """Add the edge ``u -> v`` (both directions if undirected). O(1).

        Returns:
            ``True`` if added, ``False`` if it already existed.

        Raises:
            IndexError: if ``u`` or ``v`` is out of range.
            ValueError: if ``u == v``.
        """
        self._check(u, v)
        if u == v:
            raise ValueError("self-loops are not allowed")
        if self._matrix[u][v]:
            return False
        self._matrix[u][v] = True
        if not self._directed:
            self._matrix[v][u] = True
        self._edge_count += 1
        return True

    def remove_edge(self, u: int, v: int) -> bool:
        """Remove the edge ``u -> v`` (and ``v -> u`` if undirected). O(1).

        Returns:
            ``True`` if removed, ``False`` if absent.

        Raises:
            IndexError: if ``u`` or ``v`` is out of range.
        """
        self._check(u, v)
        if not self._matrix[u][v]:
            return False
        self._matrix[u][v] = False
        if not self._directed:
            self._matrix[v][u] = False
        self._edge_count -= 1
        return True

    def has_edge(self, u: int, v: int) -> bool:
        """Return ``True`` if the edge ``u -> v`` exists. O(1).

        Raises:
            IndexError: if ``u`` or ``v`` is out of range.
        """
        self._check(u, v)
        return self._matrix[u][v]

    def neighbors(self, u: int) -> list[int]:
        """Return the (out-)neighbours of ``u``, ascending: a scan of row ``u``. O(n).

        Raises:
            IndexError: if ``u`` is out of range.
        """
        self._check(u)
        return [v for v, present in enumerate(self._matrix[u]) if present]

    def degree(self, u: int) -> int:
        """Return the neighbour count (out-degree if directed): the ``True`` cells of row ``u``. O(n).

        Raises:
            IndexError: if ``u`` is out of range.
        """
        self._check(u)
        return sum(self._matrix[u])

    def in_degree(self, u: int) -> int:
        """Return the edges INTO ``u``: the ``True`` cells of column ``u``. O(n).

        Raises:
            IndexError: if ``u`` is out of range.
        """
        self._check(u)
        return sum(row[u] for row in self._matrix)

    def edges(self) -> list[list[int]]:
        """Return every edge as ``[u, v]``, sorted; an undirected edge once, with ``u < v``. O(n^2).

        Scanning rows then columns already yields lexicographic order.
        """
        n = len(self._matrix)
        return [
            [u, v]
            for u in range(n)
            for v in range(n)
            if self._matrix[u][v] and (self._directed or u < v)
        ]

    def vertex_count(self) -> int:
        """Return ``n``. O(1)."""
        return len(self._matrix)

    def edge_count(self) -> int:
        """Return the number of edges (undirected edges counted once). O(1)."""
        return self._edge_count

    def is_directed(self) -> bool:
        """Return ``True`` for a directed graph. O(1)."""
        return self._directed

    def __repr__(self) -> str:
        """Debug view: vertex count, direction and edge list."""
        return f"AdjacencyMatrixGraph(n={self.vertex_count()}, directed={self._directed}, edges={self.edges()!r})"
