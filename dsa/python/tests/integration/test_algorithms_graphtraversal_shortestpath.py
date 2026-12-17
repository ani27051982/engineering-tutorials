"""Integration: BFS (on the tutorial queue), DFS and Dijkstra agree on reachability.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.graphtraversal.bfs import bfs
from algorithms.graphtraversal.dfs import dfs
from algorithms.shortestpath.dijkstra import dijkstra

pytestmark = pytest.mark.integration


def random_graph(rng: random.Random) -> tuple[int, list[list[int]], bool]:
    """Return ``(n, edges, directed)`` with random weighted edges (self-loops and repeats allowed)."""
    n = rng.randint(1, 25)
    directed = rng.random() < 0.5
    edges = [[rng.randrange(n), rng.randrange(n), rng.randint(0, 9)] for _ in range(rng.randint(0, 2 * n))]
    return n, edges, directed


@pytest.mark.parametrize("seed", range(30))
def test_bfs_dfs_and_dijkstra_reach_the_same_vertices(seed: int) -> None:
    rng = random.Random(seed)
    n, edges, directed = random_graph(rng)
    source = rng.randrange(n)
    by_bfs = bfs(n, edges, directed, source)
    by_dfs = dfs(n, edges, directed, source)
    reachable = {v for v, d in enumerate(dijkstra(n, edges, directed, source)) if d != -1}
    assert set(by_bfs) == set(by_dfs) == reachable
    # Each traversal visits a vertex exactly once and starts at the source.
    assert len(by_bfs) == len(set(by_bfs)) and len(by_dfs) == len(set(by_dfs))
    assert by_bfs[0] == by_dfs[0] == source


def test_bfs_order_is_non_decreasing_in_hop_distance() -> None:
    # With unit weights Dijkstra distances are hop counts, which BFS visits in order.
    rng = random.Random(3)
    edges = [[rng.randrange(30), rng.randrange(30)] for _ in range(45)]
    hops = dijkstra(30, edges, directed=False, source=0)
    order = bfs(30, edges, directed=False, source=0)
    assert [hops[v] for v in order] == sorted(hops[v] for v in order)
