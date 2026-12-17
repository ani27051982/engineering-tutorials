"""Integration: both topological sorts return valid orders on random DAGs and ``[]`` on cyclic graphs.

Cycle detection (graphtraversal) and the topological sorts (graphordering) must agree.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.graphordering.topologicalsortdfs import topological_sort_dfs
from algorithms.graphordering.topologicalsortkahn import topological_sort_kahn
from algorithms.graphtraversal.cycledetection import has_cycle

pytestmark = pytest.mark.integration


def core_is_topological_order(n: int, edges: list[list[int]], order: list[int]) -> bool:
    """True if ``order`` is a permutation of ``0..n-1`` with every edge pointing forward."""
    position = {v: i for i, v in enumerate(order)}
    return sorted(order) == list(range(n)) and all(position[u] < position[v] for u, v in edges)


@pytest.mark.parametrize("seed", range(40))
def test_core_both_topological_sorts_are_valid_on_random_dags(seed: int) -> None:
    rng = random.Random(seed)
    n = rng.randint(1, 30)
    rank = rng.sample(range(n), n)  # a hidden order; edges only go forward in it
    edges = []
    for _ in range(rng.randint(0, 3 * n)):
        a, b = rng.randrange(n), rng.randrange(n)
        if rank[a] < rank[b]:
            edges.append([a, b])
    assert not has_cycle(n, edges, directed=True)
    assert core_is_topological_order(n, edges, topological_sort_kahn(n, edges))
    assert core_is_topological_order(n, edges, topological_sort_dfs(n, edges))


@pytest.mark.parametrize("seed", range(40))
def test_core_topological_sorts_and_cycle_detection_agree(seed: int) -> None:
    rng = random.Random(700 + seed)
    n = rng.randint(1, 15)
    edges = [[rng.randrange(n), rng.randrange(n)] for _ in range(rng.randint(0, 2 * n))]
    cyclic = has_cycle(n, edges, directed=True)
    assert (topological_sort_kahn(n, edges) == []) == cyclic
    assert (topological_sort_dfs(n, edges) == []) == cyclic
