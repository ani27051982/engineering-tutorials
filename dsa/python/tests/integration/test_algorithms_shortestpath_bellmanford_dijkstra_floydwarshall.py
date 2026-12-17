"""Integration: Bellman-Ford agrees with Dijkstra on non-negative graphs; Floyd-Warshall row s agrees with both.

A* on a grid agrees with BFS distances on the same grid turned into a graph.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.graphtraversal.bfs import bfs
from algorithms.shortestpath.astar import astar_grid
from algorithms.shortestpath.bellmanford import bellman_ford
from algorithms.shortestpath.dijkstra import dijkstra
from algorithms.shortestpath.floydwarshall import floyd_warshall

pytestmark = pytest.mark.integration


def core_random_weighted_graph(rng: random.Random, low: int) -> tuple[int, list[list[int]], bool]:
    """Return ``(n, edges, directed)``: weights in ``[low, 20]``, self-loops and repeats allowed."""
    n = rng.randint(1, 15)
    directed = rng.random() < 0.6
    edges = [[rng.randrange(n), rng.randrange(n), rng.randint(low, 20)] for _ in range(rng.randint(0, 3 * n))]
    return n, edges, directed


@pytest.mark.parametrize("seed", range(40))
def test_core_three_shortest_path_algorithms_agree_on_non_negative_graphs(seed: int) -> None:
    rng = random.Random(seed)
    n, edges, directed = core_random_weighted_graph(rng, low=0)
    matrix = floyd_warshall(n, edges, directed)
    for source in range(n):
        by_dijkstra = dijkstra(n, edges, directed, source)
        by_bellman_ford = bellman_ford(n, edges, directed, source)
        assert by_bellman_ford == [None if d == -1 else d for d in by_dijkstra]
        assert matrix[source] == by_bellman_ford


@pytest.mark.parametrize("seed", range(40))
def test_core_floyd_warshall_row_agrees_with_bellman_ford_with_negative_edges(seed: int) -> None:
    rng = random.Random(100 + seed)
    n, edges, _ = core_random_weighted_graph(rng, low=-4)
    try:
        matrix = floyd_warshall(n, edges, directed=True)
    except ValueError:
        # A negative cycle somewhere: Bellman-Ford fails from every source that reaches it.
        failures = 0
        for source in range(n):
            try:
                bellman_ford(n, edges, True, source)
            except ValueError:
                failures += 1
        assert failures >= 1
        return
    for source in range(n):
        assert bellman_ford(n, edges, True, source) == matrix[source]


@pytest.mark.parametrize("seed", range(20))
def test_core_astar_agrees_with_bfs_hop_counts_on_grids(seed: int) -> None:
    rng = random.Random(200 + seed)
    rows, cols = rng.randint(1, 8), rng.randint(1, 8)
    grid = ["".join("#" if rng.random() < 0.25 else "." for _ in range(cols)) for _ in range(rows)]

    def cell(r: int, c: int) -> int:
        return r * cols + c  # row-major vertex id of a grid cell

    edges = [
        [cell(r, c), cell(r + dr, c + dc)]
        for r in range(rows)
        for c in range(cols)
        for dr, dc in ((0, 1), (1, 0))
        if r + dr < rows and c + dc < cols and grid[r][c] == "." and grid[r + dr][c + dc] == "."
    ]
    start = [rng.randrange(rows), rng.randrange(cols)]
    hops = dijkstra(rows * cols, edges, directed=False, source=cell(*start))
    reachable = set(bfs(rows * cols, edges, directed=False, source=cell(*start)))
    start_open = grid[start[0]][start[1]] == "."
    for r in range(rows):
        for c in range(cols):
            if start_open and grid[r][c] == "." and cell(r, c) in reachable:
                expected = hops[cell(r, c)]  # unit weights: Dijkstra distance = BFS hop count
            else:
                expected = -1  # wall at either end, or a different region of the grid
            assert astar_grid(grid, start, [r, c]) == expected, (grid, start, [r, c])
