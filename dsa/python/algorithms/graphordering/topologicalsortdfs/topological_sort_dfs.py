"""Topological sort as the reverse post-order of an (iterative) depth-first search.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable, Iterator

from algorithms.graphutil import Edge, build_adjacency

WHITE, GREY, BLACK = 0, 1, 2  # not seen / on the DFS stack / finished


def topological_sort_dfs(n: int, edges: Iterable[Edge]) -> list[int]:
    """Return a topological order of the DIRECTED graph, or ``[]`` if it has a cycle.

    1. DFS from every white vertex in ascending order ``0, 1, ..., n-1``,
       neighbours in adjacency (edge insertion) order.
    2. Append a vertex to ``post`` when it FINISHES (all its descendants are done).
    3. Answer: ``post`` reversed.

    Why it works: for an edge ``u -> v`` in a DAG, ``v`` finishes before ``u``
    (either ``v`` is explored inside ``u``'s call, or it was finished earlier),
    so in reversed finishing order ``u`` comes before ``v``.

    Cycle detection needs three colours: an edge to a GREY vertex (still on the
    DFS stack) is a back edge, i.e. a cycle; a self-loop is one too. A plain
    visited flag cannot tell a back edge from an edge to a finished vertex.

    With no edges the answer is ``[n-1, ..., 1, 0]`` (each vertex finishes on
    its own, in ascending order, then the list is reversed). ``n = 0`` gives
    ``[]``, the same value as "cycle", by design. The DFS keeps an explicit
    stack, so long chains do not hit Python's recursion limit.

    Raises:
        ValueError: if ``n`` is negative or an edge is malformed.
        IndexError: if an edge endpoint is not a vertex.

    Complexity: O(V + E) time, O(V + E) space.
    """
    adjacency = build_adjacency(n, edges, directed=True)
    colour = [WHITE] * n
    post: list[int] = []
    for start in range(n):
        if colour[start] != WHITE:
            continue
        colour[start] = GREY
        stack: list[tuple[int, Iterator[tuple[int, int]]]] = [(start, iter(adjacency[start]))]
        while stack:
            u, neighbours = stack[-1]
            for v, _ in neighbours:
                if colour[v] == GREY:
                    return []  # back edge: cycle (or self-loop)
                if colour[v] == WHITE:
                    colour[v] = GREY
                    stack.append((v, iter(adjacency[v])))
                    break
            else:
                colour[u] = BLACK
                post.append(u)  # u finishes
                stack.pop()
    post.reverse()
    return post


def main() -> None:
    """Order tasks by reversed DFS finishing times; then a cycle and a bad edge.

    Run from ``dsa/python``::

        python3 -m algorithms.graphordering.topologicalsortdfs.topological_sort_dfs
    """
    print("== Topological sort (DFS) ==")
    # 0 = shop, 1 = cook, 2 = set table, 3 = eat: an edge u -> v means "u before v".
    edges = [[0, 1], [1, 3], [2, 3]]
    # A vertex finishes only after everything it points to, so reversed finish order is valid.
    print(f"topological_sort_dfs(4, {edges}) -> {topological_sort_dfs(4, edges)}")
    print(
        "topological_sort_dfs(3, [[0, 1], [1, 2], [2, 0]]) -> "
        f"{topological_sort_dfs(3, [[0, 1], [1, 2], [2, 0]])} (cycle)"
    )
    print(
        f"topological_sort_dfs(2, [[1, 1]]) -> {topological_sort_dfs(2, [[1, 1]])} (a self-loop is a cycle)"
    )
    try:
        topological_sort_dfs(2, [[0, 5]])
    except IndexError as error:
        print(f"topological_sort_dfs(2, [[0, 5]]) -> error: {error}")


if __name__ == "__main__":
    main()
