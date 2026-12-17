"""Integration: union-find components equal BFS components of the graph data structure (list and matrix agree).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
from collections import deque

import pytest

from datastructures.disjointset import DisjointSet
from datastructures.graph import AdjacencyListGraph, AdjacencyMatrixGraph

pytestmark = pytest.mark.integration


def bfs_components(graph: AdjacencyListGraph | AdjacencyMatrixGraph) -> list[list[int]]:
    """Components via breadth-first search, each sorted, ordered by smallest vertex."""
    seen = [False] * graph.vertex_count()
    components: list[list[int]] = []
    for start in range(graph.vertex_count()):
        if seen[start]:
            continue
        seen[start] = True
        queue, members = deque([start]), [start]
        while queue:
            for v in graph.neighbors(queue.popleft()):
                if not seen[v]:
                    seen[v] = True
                    queue.append(v)
                    members.append(v)
        components.append(sorted(members))
    return components


@pytest.mark.parametrize("seed", range(5))
def test_union_find_groups_equal_bfs_components(seed: int) -> None:
    rng = random.Random(seed)
    n = rng.randint(1, 40)
    as_list, as_matrix = AdjacencyListGraph(n), AdjacencyMatrixGraph(n)
    dsu = DisjointSet(n)
    for _ in range(rng.randint(0, 2 * n)):
        u, v = rng.randrange(n), rng.randrange(n)
        if u == v:
            continue
        added = as_list.add_edge(u, v)
        assert as_matrix.add_edge(u, v) is added
        if added:
            dsu.union(u, v)
        assert dsu.connected(u, v)
    assert as_list.edges() == as_matrix.edges()
    assert all(as_list.neighbors(x) == as_matrix.neighbors(x) for x in range(n))
    components = bfs_components(as_list)
    assert dsu.groups() == components == bfs_components(as_matrix)
    assert dsu.count() == len(components)
