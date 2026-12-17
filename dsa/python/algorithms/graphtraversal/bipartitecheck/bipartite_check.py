"""Bipartite check: 2-colour an undirected graph with BFS, failing on an odd cycle.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable

from algorithms.graphutil import Edge, build_adjacency

# BFS uses the tutorial queue so the lessons build on each other.
from datastructures.queue import Queue

#: Colour of a vertex not reached yet.
UNCOLOURED = -1


def is_bipartite(n: int, edges: Iterable[Edge]) -> bool:
    """Return ``True`` if the vertices can be split into two sides with every edge crossing sides.

    Equivalent: the graph has no odd cycle (a self-loop is an odd cycle of
    length 1). Edges are treated as undirected; weights are ignored. The empty
    graph (``n = 0``) is bipartite.

    Raises:
        ValueError: if ``n`` is negative or an edge is malformed.
        IndexError: if an edge endpoint is not a vertex.

    Complexity: O(V + E) time and space.
    """
    return _two_colouring(n, edges) is not None


def bipartite_coloring(n: int, edges: Iterable[Edge]) -> list[int]:
    """Return the canonical 2-colouring (one 0/1 per vertex), or ``[]`` if the graph is not bipartite.

    Canonical form: every component's smallest vertex gets colour 0. A
    connected bipartite graph has exactly two 2-colourings (swap the colours),
    so pinning the smallest vertex makes the answer unique whatever traversal
    produced it. Note ``n = 0`` also returns ``[]`` although it is bipartite:
    use :func:`is_bipartite` for the yes/no answer.

    Raises:
        ValueError: if ``n`` is negative or an edge is malformed.
        IndexError: if an edge endpoint is not a vertex.

    Complexity: O(V + E) time and space.
    """
    colouring = _two_colouring(n, edges)
    return colouring if colouring is not None else []


def _two_colouring(n: int, edges: Iterable[Edge]) -> list[int] | None:
    """BFS from each uncoloured vertex in ascending order; ``None`` on the first same-colour edge.

    Invariant: every coloured vertex's colour differs from its BFS parent's.
    BFS colours by distance parity from the start, so an edge between two
    vertices of the same colour closes an odd cycle and no 2-colouring exists.
    Every component is checked, not only the one containing vertex 0.
    """
    adjacency = build_adjacency(n, edges, directed=False)
    colour = [UNCOLOURED] * n
    for start in range(n):
        if colour[start] != UNCOLOURED:
            continue
        colour[start] = 0  # the smallest vertex of its component: canonical colour 0
        frontier: Queue[int] = Queue()
        frontier.enqueue(start)
        while not frontier.is_empty():
            u = frontier.dequeue()
            for v, _ in adjacency[u]:
                if colour[v] == UNCOLOURED:
                    colour[v] = 1 - colour[u]
                    frontier.enqueue(v)
                elif colour[v] == colour[u]:
                    return None  # odd cycle (a self-loop included)
    return colour
