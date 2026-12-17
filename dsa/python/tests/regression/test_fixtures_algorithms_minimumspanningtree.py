"""Regression: algorithms/minimumspanningtree.json (Kruskal and Prim).

* Kruskal must return ``kruskal_edges`` EXACTLY (order and orientation).
* Prim must match ``total_weight`` and ``edge_count``; when ``mst_unique`` is
  true its normalised edge set must also equal ``normalised_edges`` (with ties,
  Prim may legitimately pick a different tree of the same weight).
* Both results must be acyclic (a forest), checked here with a small union-find.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.minimumspanningtree.kruskal import UnionFind, kruskal
from algorithms.minimumspanningtree.prim import prim
from tests.support import ERROR, assert_same, load_fixture

pytestmark = pytest.mark.regression

MST = load_fixture("algorithms/minimumspanningtree.json")["mst"]


def core_normalise_edges(edges: list[list[int]]) -> list[list[int]]:
    """Map each ``[u, v, w]`` to ``[min, max, w]`` and sort the list lexicographically."""
    return sorted([min(u, v), max(u, v), w] for u, v, w in edges)


def core_assert_forest(n: int, edges: list[list[int]], context: str) -> None:
    """Fail if ``edges`` contains a cycle."""
    sets = UnionFind(n)
    for u, v, _ in edges:
        assert sets.union(u, v), f"{context}: edge {[u, v]} closes a cycle"


@pytest.mark.parametrize("case", [pytest.param(c, id=c["name"]) for c in MST])
def test_minimumspanningtree_kruskal(case: dict[str, Any]) -> None:
    if case["kruskal_edges"] == ERROR:
        with pytest.raises((ValueError, IndexError)):
            kruskal(case["n"], case["edges"])
        return
    result = kruskal(case["n"], case["edges"])
    assert_same(result, case["kruskal_edges"], case["name"])
    assert_same(sum(w for _, _, w in result), case["total_weight"], case["name"])
    assert_same(len(result), case["edge_count"], case["name"])
    core_assert_forest(case["n"], result, case["name"])


@pytest.mark.parametrize("case", [pytest.param(c, id=c["name"]) for c in MST])
def test_minimumspanningtree_prim(case: dict[str, Any]) -> None:
    if case["total_weight"] == ERROR:
        with pytest.raises((ValueError, IndexError)):
            prim(case["n"], case["edges"])
        return
    result = prim(case["n"], case["edges"])
    assert_same(sum(w for _, _, w in result), case["total_weight"], case["name"])
    assert_same(len(result), case["edge_count"], case["name"])
    core_assert_forest(case["n"], result, case["name"])
    if case["mst_unique"]:
        assert_same(core_normalise_edges(result), case["normalised_edges"], case["name"])
