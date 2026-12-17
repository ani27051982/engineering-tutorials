"""Bellman-Ford single-source shortest paths: negative weights allowed, negative cycles detected.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable

from algorithms.graphutil import Edge, check_vertex, check_vertex_count


def bellman_ford(n: int, edges: Iterable[Edge], directed: bool, source: int) -> list[int | None]:
    """Return the shortest distance from ``source`` to every vertex; ``None`` marks unreachable ones.

    ``-1`` cannot mean "unreachable" here, because with negative weights ``-1``
    is a perfectly real distance, hence ``None`` (JSON ``null``).

    Arcs: each edge ``[u, v, w]`` gives ``u -> v``; an undirected edge also gives
    ``v -> u``. (So a negative undirected edge is a negative cycle ``u -> v -> u``.)

    1. ``dist[source] = 0``, everything else unknown.
    2. Up to ``n - 1`` rounds: relax every arc in edge order, skipping arcs whose
       tail is still unreachable (``None + w`` is meaningless; treating it as
       "infinity plus a negative weight" is a classic bug). Stop early after a
       round that changes nothing.
    3. One more round: if any arc can still improve a distance, a negative
       cycle is reachable from ``source`` and no shortest paths exist.

    Invariant: after round ``k``, ``dist[v]`` is at most the length of the
    shortest path to ``v`` that uses at most ``k`` edges. A shortest simple path
    has at most ``n - 1`` edges, hence ``n - 1`` rounds. A negative cycle that the
    source cannot reach never gets relaxed and is ignored.

    Raises:
        ValueError: if ``n`` is negative, an edge is malformed, or a negative
            cycle is reachable from ``source``.
        IndexError: if ``source`` or an edge endpoint is not a vertex.

    Complexity: O(V * E) time, O(V + E) space (distances + arc list).
    """
    check_vertex_count(n)
    arcs: list[tuple[int, int, int]] = []
    for edge in edges:
        u, v, w = _parse_edge(edge)
        check_vertex(n, u)
        check_vertex(n, v)
        arcs.append((u, v, w))
        if not directed:
            arcs.append((v, u, w))
    check_vertex(n, source)

    dist: list[int | None] = [None] * n
    dist[source] = 0
    for _ in range(n - 1):
        if not _relax_all(arcs, dist):
            break  # nothing changed: distances are final
    if _relax_all(arcs, dist):
        raise ValueError("negative cycle reachable from the source")
    return dist


def _relax_all(arcs: list[tuple[int, int, int]], dist: list[int | None]) -> bool:
    """Relax every arc once in order; return ``True`` if any distance improved."""
    changed = False
    for u, v, w in arcs:
        du = dist[u]
        if du is None:
            continue  # unreachable tail: never relax from it
        dv = dist[v]
        if dv is None or du + w < dv:
            dist[v] = du + w
            changed = True
    return changed


def _parse_edge(edge: Edge) -> tuple[int, int, int]:
    """Return ``(u, v, w)`` from ``[u, v]`` (weight 1) or ``[u, v, w]``."""
    if len(edge) == 2:
        return edge[0], edge[1], 1
    if len(edge) == 3:
        return edge[0], edge[1], edge[2]
    raise ValueError(f"edge must be [u, v] or [u, v, w], got {list(edge)!r}")


def main() -> None:
    """Shortest distances with negative edges, unreachable vertices and a negative-cycle error.

    Run from ``dsa/python``::

        python3 -m algorithms.shortestpath.bellmanford.bellman_ford
    """
    print("== Bellman-Ford ==")
    # 0 -> 2 directly costs 5, but 0 -> 1 -> 2 costs 4 + (-3) = 1: a negative edge Dijkstra would refuse.
    edges = [[0, 1, 4], [0, 2, 5], [1, 2, -3], [2, 3, 2]]
    print(f"bellman_ford(5, {edges}, directed, 0) -> {bellman_ford(5, edges, True, 0)} (None: unreachable)")
    print(f"bellman_ford(1, [], directed, 0) -> {bellman_ford(1, [], True, 0)}")
    # A cycle whose total weight is negative has no shortest path: each lap makes it cheaper.
    cycle = [[0, 1, 1], [1, 2, -2], [2, 1, 1]]
    try:
        bellman_ford(3, cycle, True, 0)
    except ValueError as error:
        print(f"bellman_ford(3, {cycle}, directed, 0) -> error: {error}")


if __name__ == "__main__":
    main()
