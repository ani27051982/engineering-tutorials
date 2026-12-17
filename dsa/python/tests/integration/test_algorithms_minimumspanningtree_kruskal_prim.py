"""Integration: Kruskal and Prim build forests of the same total weight and size.

The forest also connects exactly the connected components of the graph.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from algorithms.graphtraversal.connectedcomponents import connected_components
from algorithms.graphtraversal.cycledetection import has_cycle
from algorithms.minimumspanningtree.kruskal import kruskal
from algorithms.minimumspanningtree.prim import prim

pytestmark = pytest.mark.integration


@pytest.mark.parametrize("seed", range(50))
def test_core_kruskal_and_prim_agree_on_total_weight(seed: int) -> None:
    rng = random.Random(seed)
    n = rng.randint(0, 20)
    edges = [] if n == 0 else [
        [rng.randrange(n), rng.randrange(n), rng.randint(-5, 15)] for _ in range(rng.randint(0, 3 * n))
    ]
    by_kruskal, by_prim = kruskal(n, edges), prim(n, edges)
    assert sum(w for *_, w in by_kruskal) == sum(w for *_, w in by_prim)
    components = connected_components(n, edges)
    assert len(by_kruskal) == len(by_prim) == n - len(components)
    for forest in (by_kruskal, by_prim):
        assert not has_cycle(n, forest, directed=False)
        assert connected_components(n, forest) == components


@pytest.mark.parametrize("seed", range(20))
def test_core_kruskal_and_prim_pick_the_same_edges_when_weights_are_distinct(seed: int) -> None:
    rng = random.Random(300 + seed)
    n = rng.randint(2, 15)
    pairs = {(rng.randrange(n), rng.randrange(n)) for _ in range(3 * n)}
    weights = rng.sample(range(1000), len(pairs))  # distinct weights: the MST is unique
    edges = [[u, v, w] for (u, v), w in zip(sorted(pairs), weights) if u != v]

    def normalise(forest: list[list[int]]) -> list[list[int]]:
        return sorted([min(u, v), max(u, v), w] for u, v, w in forest)

    assert normalise(kruskal(n, edges)) == normalise(prim(n, edges))
