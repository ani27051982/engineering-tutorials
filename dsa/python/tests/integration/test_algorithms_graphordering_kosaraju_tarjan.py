"""Integration: Kosaraju and Tarjan find the same strongly connected components.

Cross-checks: a graph is a DAG exactly when every SCC is a singleton without a
self-loop, i.e. exactly when the topological sorts succeed; and on the
symmetric closure of a graph, SCCs equal the connected components.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.graphordering.kosaraju import kosaraju
from algorithms.graphordering.tarjan import tarjan
from algorithms.graphordering.topologicalsortkahn import topological_sort_kahn
from algorithms.graphtraversal.connectedcomponents import connected_components

pytestmark = pytest.mark.integration


def core_random_digraph(rng: random.Random) -> tuple[int, list[list[int]]]:
    """Return ``(n, edges)`` of a random directed multigraph (self-loops allowed)."""
    n = rng.randint(1, 25)
    return n, [[rng.randrange(n), rng.randrange(n)] for _ in range(rng.randint(0, 2 * n))]


@pytest.mark.parametrize("seed", range(50))
def test_core_kosaraju_and_tarjan_agree(seed: int) -> None:
    rng = random.Random(seed)
    n, edges = core_random_digraph(rng)
    components = kosaraju(n, edges)
    assert tarjan(n, edges) == components
    assert sorted(v for group in components for v in group) == list(range(n))
    is_dag = all(len(group) == 1 for group in components) and all(u != v for u, v in edges)
    assert is_dag == (topological_sort_kahn(n, edges) != [])


@pytest.mark.parametrize("seed", range(20))
def test_core_scc_of_symmetric_graph_equals_connected_components(seed: int) -> None:
    rng = random.Random(400 + seed)
    n, edges = core_random_digraph(rng)
    both_ways = edges + [[v, u] for u, v in edges]
    assert kosaraju(n, both_ways) == tarjan(n, both_ways) == connected_components(n, edges)
