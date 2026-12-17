"""Tarjan's strongly connected components: one DFS with discovery indices and low-links.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable, Iterator

from algorithms.graphutil import Edge, build_adjacency

UNVISITED = -1


def tarjan(n: int, edges: Iterable[Edge]) -> list[list[int]]:
    """Return the strongly connected components, normalised (each sorted, ordered by smallest vertex).

    One DFS from ``0, 1, ..., n-1`` (skipping visited vertices). Each vertex gets

    * ``index[u]``: its discovery number (0, 1, 2, ... in DFS order);
    * ``low[u]``: the smallest index reachable from ``u``'s DFS subtree using
      tree edges plus at most one edge to a vertex that is STILL ON THE STACK.

    Every discovered vertex is pushed on an explicit SCC stack. After ``u``'s
    neighbours are done:

    * tree child ``v``: ``low[u] = min(low[u], low[v])``;
    * already visited ``v`` still on the stack: ``low[u] = min(low[u], index[v])``;
    * visited ``v`` NOT on the stack belongs to an SCC that is already complete,
      so it must be ignored. Using it is the classic Tarjan bug: it glues
      separate components together.

    If ``low[u] == index[u]``, nothing below ``u`` reaches above it: ``u`` is the
    root of an SCC, made of ``u`` and everything above it on the stack; pop them.

    The DFS "call stack" is explicit (iterators of remaining neighbours), so no
    recursion limit applies; the parent's low-link is updated when a child frame
    is popped, exactly where the recursive version would update it after the call.
    ``n = 0`` gives ``[]``. A self-loop does not merge anything.

    Raises:
        ValueError: if ``n`` is negative or an edge is malformed.
        IndexError: if an edge endpoint is not a vertex.

    Complexity: O(V + E) time, O(V) extra space besides the adjacency lists.
    """
    adjacency = build_adjacency(n, edges, directed=True)
    index = [UNVISITED] * n
    low = [0] * n
    on_stack = [False] * n
    scc_stack: list[int] = []
    components: list[list[int]] = []
    counter = 0

    for start in range(n):
        if index[start] != UNVISITED:
            continue
        index[start] = low[start] = counter
        counter += 1
        scc_stack.append(start)
        on_stack[start] = True
        calls: list[tuple[int, Iterator[tuple[int, int]]]] = [(start, iter(adjacency[start]))]
        while calls:
            u, neighbours = calls[-1]
            for v, _ in neighbours:
                if index[v] == UNVISITED:
                    index[v] = low[v] = counter  # "call" visit(v)
                    counter += 1
                    scc_stack.append(v)
                    on_stack[v] = True
                    calls.append((v, iter(adjacency[v])))
                    break
                if on_stack[v]:
                    low[u] = min(low[u], index[v])
            else:
                calls.pop()  # visit(u) returns
                if calls:
                    parent = calls[-1][0]
                    low[parent] = min(low[parent], low[u])
                if low[u] == index[u]:
                    component: list[int] = []
                    while True:
                        x = scc_stack.pop()
                        on_stack[x] = False
                        component.append(x)
                        if x == u:
                            break
                    components.append(component)
    return _normalise(components)


def _normalise(groups: list[list[int]]) -> list[list[int]]:
    """Sort each group ascending, then order the groups by their smallest vertex."""
    return sorted((sorted(group) for group in groups), key=lambda group: group[0])


def main() -> None:
    """Find strongly connected components with one DFS and low-links, then an out-of-range edge.

    Run from ``dsa/python``::

        python3 -m algorithms.graphordering.tarjan.tarjan
    """
    print("== Tarjan ==")
    # Two cycles (0 -> 1 -> 2 -> 0 and 3 <-> 4) joined by a one-way edge 2 -> 3, plus vertex 5.
    edges = [[0, 1], [1, 2], [2, 0], [2, 3], [3, 4], [4, 3], [4, 5]]
    # Same components as Kosaraju, in one pass: a vertex whose low-link equals its index roots an SCC.
    print(f"tarjan(6, {edges}) -> {tarjan(6, edges)}")
    print(f"tarjan(3, [[0, 1], [1, 2], [2, 0]]) -> {tarjan(3, [[0, 1], [1, 2], [2, 0]])} (one big cycle)")
    print(f"tarjan(2, []) -> {tarjan(2, [])}")
    try:
        tarjan(2, [[0, 2]])
    except IndexError as error:
        print(f"tarjan(2, [[0, 2]]) -> error: {error}")


if __name__ == "__main__":
    main()
