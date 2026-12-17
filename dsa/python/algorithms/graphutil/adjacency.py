"""Turn the plain graph inputs every graph lesson takes into adjacency lists.

Graph algorithms in this repo take plain inputs instead of a ``Graph`` object:

* ``n``: the number of vertices, numbered ``0..n-1``;
* ``edges``: a sequence of ``[u, v]`` or ``[u, v, w]`` (weight ``w`` defaults to 1);
* ``directed``: whether ``[u, v]`` means only ``u -> v``.

This module is support code, not a lesson: it is shared by every folder under
``algorithms/graphtraversal``, ``algorithms/shortestpath``, ``algorithms/graphordering``
and ``algorithms/minimumspanningtree``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable, Sequence
from typing import TypeAlias

#: One edge as given by the caller: ``[u, v]`` or ``[u, v, w]``.
Edge: TypeAlias = Sequence[int]
#: ``adjacency[u]`` lists ``(v, weight)`` pairs in edge insertion order.
Adjacency: TypeAlias = list[list[tuple[int, int]]]


def check_vertex_count(n: int) -> None:
    """Reject a negative vertex count.

    Raises:
        ValueError: if ``n`` is negative.
    """
    if n < 0:
        raise ValueError("vertex count must be non-negative")


def check_vertex(n: int, u: int) -> None:
    """Reject a vertex id outside ``0..n-1``.

    Raises:
        IndexError: if ``u`` is not a vertex of a graph with ``n`` vertices.
    """
    if not 0 <= u < n:
        raise IndexError(f"vertex {u} out of range [0, {n})")


def build_adjacency(n: int, edges: Iterable[Edge], directed: bool) -> Adjacency:
    """Return adjacency lists for ``n`` vertices and the given edges.

    Order matters: ``adjacency[u]`` keeps the order in which edges were listed,
    and an undirected edge ``[u, v]`` is appended to ``adjacency[u]`` and
    ``adjacency[v]`` at the moment it is read. Traversals visit neighbours in
    this order, which is what makes their output identical in every language.

    Raises:
        ValueError: if ``n`` is negative or an edge does not have 2 or 3 entries.
        IndexError: if an edge names a vertex outside ``0..n-1``.

    Complexity: O(V + E) time and space.
    """
    check_vertex_count(n)
    adjacency: Adjacency = [[] for _ in range(n)]
    for edge in edges:
        if len(edge) == 2:
            u, v = edge
            weight = 1
        elif len(edge) == 3:
            u, v, weight = edge
        else:
            raise ValueError(f"edge must be [u, v] or [u, v, w], got {list(edge)!r}")
        check_vertex(n, u)
        check_vertex(n, v)
        adjacency[u].append((v, weight))
        if not directed:
            adjacency[v].append((u, weight))
    return adjacency
