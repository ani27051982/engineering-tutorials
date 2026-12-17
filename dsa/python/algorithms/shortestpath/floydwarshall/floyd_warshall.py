"""Floyd-Warshall all-pairs shortest paths by dynamic programming over intermediate vertices.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable

from algorithms.graphutil import Edge, check_vertex, check_vertex_count


def floyd_warshall(n: int, edges: Iterable[Edge], directed: bool) -> list[list[int | None]]:
    """Return the ``n x n`` distance matrix: ``[i][j]`` = shortest distance, ``None`` if unreachable.

    1. ``d[i][i] = 0``, every other entry unknown (``None``, i.e. +infinity).
    2. Each edge sets ``d[u][v] = min(d[u][v], w)`` (both directions if
       undirected). Parallel edges keep the cheapest; a positive self-loop never
       beats 0, a negative one makes ``d[u][u] < 0``.
    3. For ``k = 0 .. n-1`` (OUTERMOST loop), for every pair ``(i, j)``:
       ``d[i][j] = min(d[i][j], d[i][k] + d[k][j])``.

    Invariant: after the round for ``k``, ``d[i][j]`` is the shortest distance
    from ``i`` to ``j`` using only intermediate vertices ``0..k``. That is why
    ``k`` must be the outer loop: with ``k`` inside, ``d[i][k]`` is read before
    it is final and the answers are wrong.

    Afterwards a negative diagonal entry means a negative cycle somewhere; the
    whole call then fails (one simple rule, even for vertices that cannot reach
    the cycle). ``n = 0`` gives ``[]``.

    Raises:
        ValueError: if ``n`` is negative, an edge is malformed, or the graph
            contains a negative cycle.
        IndexError: if an edge endpoint is not a vertex.

    Complexity: O(V^3) time, O(V^2) space.
    """
    check_vertex_count(n)
    dist: list[list[int | None]] = [[0 if i == j else None for j in range(n)] for i in range(n)]
    for edge in edges:
        u, v, w = _parse_edge(edge)
        check_vertex(n, u)
        check_vertex(n, v)
        pairs = [(u, v)] if directed else [(u, v), (v, u)]
        for a, b in pairs:
            current = dist[a][b]
            if current is None or w < current:
                dist[a][b] = w
    for k in range(n):
        row_k = dist[k]
        for i in range(n):
            via = dist[i][k]
            if via is None:
                continue  # i cannot reach k: nothing to gain through k
            row_i = dist[i]
            for j in range(n):
                tail = row_k[j]
                if tail is None:
                    continue
                through = via + tail
                current = row_i[j]
                if current is None or through < current:
                    row_i[j] = through
    for i in range(n):
        diagonal = dist[i][i]
        if diagonal is not None and diagonal < 0:
            raise ValueError("graph contains a negative cycle")
    return dist


def _parse_edge(edge: Edge) -> tuple[int, int, int]:
    """Return ``(u, v, w)`` from ``[u, v]`` (weight 1) or ``[u, v, w]``."""
    if len(edge) == 2:
        return edge[0], edge[1], 1
    if len(edge) == 3:
        return edge[0], edge[1], edge[2]
    raise ValueError(f"edge must be [u, v] or [u, v, w], got {list(edge)!r}")


def main() -> None:
    """Compute all-pairs shortest distances, then the negative-cycle error.

    Run from ``dsa/python``::

        python3 -m algorithms.shortestpath.floydwarshall.floyd_warshall
    """
    print("== Floyd-Warshall ==")
    edges = [[0, 1, 3], [1, 2, -1], [0, 2, 5], [2, 3, 2]]
    print(f"floyd_warshall(4, {edges}, directed):")
    # Row i is the distance from i to every vertex; None means there is no path.
    for i, row in enumerate(floyd_warshall(4, edges, True)):
        print(f"  from {i} -> {row}")
    print(f"floyd_warshall(2, [], undirected) -> {floyd_warshall(2, [], False)}")
    try:
        floyd_warshall(2, [[0, 1, -1]], False)
    except ValueError as error:
        # An undirected negative edge is a two-edge negative cycle (0 -> 1 -> 0).
        print(f"floyd_warshall(2, [[0, 1, -1]], undirected) -> error: {error}")


if __name__ == "__main__":
    main()
