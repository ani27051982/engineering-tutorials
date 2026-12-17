"""Connected components of an undirected graph, found with BFS on the tutorial queue.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Iterable

from algorithms.graphutil import Edge, build_adjacency

# BFS uses the tutorial queue so the lessons build on each other.
from datastructures.queue import Queue


def connected_components(n: int, edges: Iterable[Edge]) -> list[list[int]]:
    """Return the connected components, normalised: each sorted, components ordered by smallest vertex.

    Edges are always treated as undirected (``[u, v]`` connects both ways), and
    weights are ignored. Start a BFS from every vertex not yet seen, in
    ascending order; everything that BFS reaches is one component. Isolated
    vertices are singleton components, and ``n = 0`` gives ``[]``.

    Because starts are tried in ascending order, each component's first vertex
    is its smallest, so the components come out already ordered; only the
    members of each need sorting.

    Raises:
        ValueError: if ``n`` is negative or an edge is malformed.
        IndexError: if an edge endpoint is not a vertex.

    Complexity: O(V + E) time for the traversal (plus O(V log V) to sort the
    members), O(V + E) space.
    """
    adjacency = build_adjacency(n, edges, directed=False)
    seen = [False] * n
    components: list[list[int]] = []
    for start in range(n):
        if seen[start]:
            continue
        seen[start] = True
        component: list[int] = []
        frontier: Queue[int] = Queue()
        frontier.enqueue(start)
        while not frontier.is_empty():
            u = frontier.dequeue()
            component.append(u)
            for v, _ in adjacency[u]:
                if not seen[v]:
                    seen[v] = True  # mark on enqueue: never queued twice
                    frontier.enqueue(v)
        components.append(sorted(component))
    return components


def main() -> None:
    """Split an undirected graph into its connected components, then an out-of-range edge.

    Run from ``dsa/python``::

        python3 -m algorithms.graphtraversal.connectedcomponents.connected_components
    """
    print("== Connected components ==")
    edges = [[0, 1], [1, 2], [3, 4], [6, 5]]
    # Each component is sorted and the list is ordered by smallest vertex, so the answer is canonical.
    print(f"connected_components(7, {edges}) -> {connected_components(7, edges)}")
    print(f"connected_components(3, []) -> {connected_components(3, [])} (no edges: every vertex alone)")
    print(f"connected_components(0, []) -> {connected_components(0, [])}")
    try:
        connected_components(3, [[0, 3]])
    except IndexError as error:
        print(f"connected_components(3, [[0, 3]]) -> error: {error}")


if __name__ == "__main__":
    main()
