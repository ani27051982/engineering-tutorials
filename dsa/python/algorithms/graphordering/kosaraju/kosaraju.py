"""Kosaraju's strongly connected components: DFS finish order, then DFS on the transposed graph.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable, Iterator

from algorithms.graphutil import Edge, build_adjacency


def kosaraju(n: int, edges: Iterable[Edge]) -> list[list[int]]:
    """Return the strongly connected components, normalised (each sorted, ordered by smallest vertex).

    Two vertices are in the same SCC when each can reach the other. Edges are
    directed; weights are ignored; a self-loop does not merge anything.

    1. **Pass 1:** DFS over the graph from ``0, 1, ..., n-1`` (skipping visited
       vertices) and record vertices in the order they FINISH.
    2. Build the transposed graph (every edge reversed).
    3. **Pass 2:** take vertices in DECREASING finish time; each one not yet
       assigned starts a DFS on the transposed graph, and everything that DFS
       reaches (and is unassigned) is one SCC.

    Why it works: the vertex that finishes last lies in a *source* SCC of the
    condensation (the DAG of SCCs). In the transposed graph that SCC becomes a
    sink, so a DFS from it cannot leak into any other SCC. Removing it and
    repeating peels SCCs off one at a time. Running pass 2 on the ORIGINAL graph
    would leak into downstream components: a classic bug.

    Both DFS passes use explicit stacks (no recursion limit). ``n = 0`` gives ``[]``.

    Raises:
        ValueError: if ``n`` is negative or an edge is malformed.
        IndexError: if an edge endpoint is not a vertex.

    Complexity: O(V + E) time, O(V + E) space (the transposed graph).
    """
    adjacency = build_adjacency(n, edges, directed=True)
    transposed: list[list[int]] = [[] for _ in range(n)]
    for u in range(n):
        for v, _ in adjacency[u]:
            transposed[v].append(u)

    # Pass 1: finishing order on the original graph.
    seen = [False] * n
    finish: list[int] = []
    for start in range(n):
        if seen[start]:
            continue
        seen[start] = True
        stack: list[tuple[int, Iterator[tuple[int, int]]]] = [(start, iter(adjacency[start]))]
        while stack:
            u, neighbours = stack[-1]
            for v, _ in neighbours:
                if not seen[v]:
                    seen[v] = True
                    stack.append((v, iter(adjacency[v])))
                    break
            else:
                finish.append(u)
                stack.pop()

    # Pass 2: trees of a DFS on the transposed graph, latest finisher first.
    assigned = [False] * n
    components: list[list[int]] = []
    for root in reversed(finish):
        if assigned[root]:
            continue
        assigned[root] = True
        component: list[int] = []
        pending = [root]  # visiting order inside one tree does not matter: only membership does
        while pending:
            u = pending.pop()
            component.append(u)
            for v in transposed[u]:
                if not assigned[v]:
                    assigned[v] = True
                    pending.append(v)
        components.append(component)
    return _normalise(components)


def _normalise(groups: list[list[int]]) -> list[list[int]]:
    """Sort each group ascending, then order the groups by their smallest vertex."""
    return sorted((sorted(group) for group in groups), key=lambda group: group[0])


def main() -> None:
    """Find strongly connected components with two DFS passes, then an out-of-range edge.

    Run from ``dsa/python``::

        python3 -m algorithms.graphordering.kosaraju.kosaraju
    """
    print("== Kosaraju ==")
    # Two cycles (0 -> 1 -> 2 -> 0 and 3 <-> 4) joined by a one-way edge 2 -> 3, plus vertex 5.
    edges = [[0, 1], [1, 2], [2, 0], [2, 3], [3, 4], [4, 3], [4, 5]]
    print(f"kosaraju(6, {edges}) -> {kosaraju(6, edges)}")
    # A DAG has no cycles, so every vertex is its own component.
    print(f"kosaraju(3, [[0, 1], [1, 2]]) -> {kosaraju(3, [[0, 1], [1, 2]])}")
    print(f"kosaraju(0, []) -> {kosaraju(0, [])}")
    try:
        kosaraju(2, [[0, 2]])
    except IndexError as error:
        print(f"kosaraju(2, [[0, 2]]) -> error: {error}")


if __name__ == "__main__":
    main()
