"""Integration 3: BFS (on the tutorial queue), DFS and Dijkstra agree on reachability."""

from __future__ import annotations

import random

import pytest

from algorithms.graph import Graph

pytestmark = pytest.mark.integration


def random_graph(rng: random.Random) -> Graph:
    n = rng.randint(1, 25)
    g = Graph(n, directed=rng.random() < 0.5)
    for _ in range(rng.randint(0, 2 * n)):
        g.add_edge(rng.randrange(n), rng.randrange(n), rng.randint(0, 9))
    return g


@pytest.mark.parametrize("seed", range(30))
def test_bfs_dfs_and_dijkstra_reach_the_same_vertices(seed: int) -> None:
    rng = random.Random(seed)
    g = random_graph(rng)
    source = rng.randrange(g.vertex_count)
    bfs, dfs = g.bfs(source), g.dfs(source)
    reachable = {v for v, d in enumerate(g.dijkstra(source)) if d != -1}
    assert set(bfs) == set(dfs) == reachable
    # Each traversal visits a vertex exactly once and starts at the source.
    assert len(bfs) == len(set(bfs)) and len(dfs) == len(set(dfs))
    assert bfs[0] == dfs[0] == source


def test_bfs_order_is_non_decreasing_in_hop_distance() -> None:
    # With unit weights Dijkstra distances are hop counts, which BFS visits in order.
    rng = random.Random(3)
    g = Graph(30)
    for _ in range(45):
        g.add_edge(rng.randrange(30), rng.randrange(30))
    hops = g.dijkstra(0)
    assert [hops[v] for v in g.bfs(0)] == sorted(hops[v] for v in g.bfs(0))
