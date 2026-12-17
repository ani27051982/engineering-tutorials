"""Cycle detection in directed and undirected multigraphs, with an iterative DFS.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable, Iterator

from algorithms.graphutil import Adjacency, Edge, build_adjacency

# Vertex colours of the directed DFS.
WHITE, GREY, BLACK = 0, 1, 2  # not seen / on the DFS stack / finished


def has_cycle(n: int, edges: Iterable[Edge], directed: bool) -> bool:
    """Return ``True`` if the graph contains a cycle (multigraph semantics: self-loops and parallel edges count).

    * **Directed:** three-colour DFS started from every white vertex in
      ascending order. An edge into a GREY vertex (an ancestor still on the DFS
      stack) is a back edge and closes a cycle; a self-loop is the shortest such
      edge. An edge into a BLACK (finished) vertex is NOT a cycle: in the diamond
      ``0->1->3, 0->2->3`` vertex 3 is reached twice but no path returns.
    * **Undirected:** a self-loop is a cycle and two parallel edges ``u-v`` form
      a cycle of length 2. The DFS therefore skips only the EDGE it arrived by
      (tracked by its index), not every edge back to the parent vertex.
      Any other edge to an already seen vertex closes a cycle.

    Starting from every vertex (not just 0) finds cycles in any component.
    Weights are ignored. The DFS keeps an explicit stack, so long paths do not
    hit Python's recursion limit.

    Raises:
        ValueError: if ``n`` is negative or an edge is malformed.
        IndexError: if an edge endpoint is not a vertex.

    Complexity: O(V + E) time, O(V + E) space.
    """
    edge_list = list(edges)
    adjacency = build_adjacency(n, edge_list, directed)  # validates before any work
    if directed:
        return _directed_has_cycle(n, adjacency)
    return _undirected_has_cycle(n, edge_list)


def _directed_has_cycle(n: int, adjacency: Adjacency) -> bool:
    """Three-colour iterative DFS; ``True`` on the first edge into a GREY vertex."""
    colour = [WHITE] * n
    for start in range(n):
        if colour[start] != WHITE:
            continue
        colour[start] = GREY
        # Each frame is (vertex, iterator over its remaining neighbours).
        stack: list[tuple[int, Iterator[tuple[int, int]]]] = [(start, iter(adjacency[start]))]
        while stack:
            u, neighbours = stack[-1]
            for v, _ in neighbours:
                if colour[v] == GREY:
                    return True  # back edge to an ancestor (or a self-loop)
                if colour[v] == WHITE:
                    colour[v] = GREY
                    stack.append((v, iter(adjacency[v])))
                    break
            else:
                colour[u] = BLACK  # every neighbour explored: u leaves the stack
                stack.pop()
    return False


def _undirected_has_cycle(n: int, edge_list: list[Edge]) -> bool:
    """Iterative DFS that ignores only the edge (by index) it arrived through."""
    incident: list[list[tuple[int, int]]] = [[] for _ in range(n)]  # (neighbour, edge index)
    for index, edge in enumerate(edge_list):
        u, v = edge[0], edge[1]
        incident[u].append((v, index))
        incident[v].append((u, index))  # a self-loop appears twice in incident[u]
    seen = [False] * n
    for start in range(n):
        if seen[start]:
            continue
        seen[start] = True
        # Each frame is (vertex, index of the edge we arrived by, remaining incident edges).
        stack: list[tuple[int, int, Iterator[tuple[int, int]]]] = [(start, -1, iter(incident[start]))]
        while stack:
            _, arrived_by, incidences = stack[-1]
            for v, index in incidences:
                if index == arrived_by:
                    continue  # the tree edge back to the parent, not a cycle
                if seen[v]:
                    return True  # a second route to v: self-loop, parallel edge or longer cycle
                seen[v] = True
                stack.append((v, index, iter(incident[v])))
                break
            else:
                stack.pop()
    return False


def main() -> None:
    """Detect cycles in directed and undirected graphs, including self-loops, then a malformed edge.

    Run from ``dsa/python``::

        python3 -m algorithms.graphtraversal.cycledetection.cycle_detection
    """
    print("== Cycle detection ==")
    triangle = [[0, 1], [1, 2], [2, 0]]
    path = [[0, 1], [1, 2]]
    print(f"has_cycle(3, {triangle}, undirected) -> {has_cycle(3, triangle, False)}")
    print(f"has_cycle(3, {path}, undirected) -> {has_cycle(3, path, False)}")
    # Direction matters: 0 -> 1, 0 -> 2, 1 -> 2 is a diamond with no way back, so no cycle.
    diamond = [[0, 1], [0, 2], [1, 2]]
    print(
        f"has_cycle(3, {diamond}, directed) -> {has_cycle(3, diamond, True)}, "
        f"undirected -> {has_cycle(3, diamond, False)}"
    )
    # Multigraph semantics: a self-loop, or two parallel undirected edges, is already a cycle.
    print(f"has_cycle(2, [[1, 1]], directed) -> {has_cycle(2, [[1, 1]], True)}")
    print(f"has_cycle(2, [[0, 1], [0, 1]], undirected) -> {has_cycle(2, [[0, 1], [0, 1]], False)}")
    print(f"has_cycle(0, [], undirected) -> {has_cycle(0, [], False)}")
    try:
        has_cycle(3, [[0, 1, 2, 3]], True)
    except ValueError as error:
        print(f"has_cycle(3, [[0, 1, 2, 3]], directed) -> error: {error}")


if __name__ == "__main__":
    main()
