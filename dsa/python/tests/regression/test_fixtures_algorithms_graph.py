"""Regression: algorithms/graph.json (BFS, DFS, Dijkstra, Kahn's topological sort).

Cases are already in the plain-input shape the graph lessons take:
``n``, ``edges`` (``[u, v]`` or ``[u, v, w]``), ``directed`` and ``source``.
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.graphordering.topologicalsortkahn import topological_sort_kahn
from algorithms.graphtraversal.bfs import bfs
from algorithms.graphtraversal.dfs import dfs
from algorithms.shortestpath.dijkstra import dijkstra
from tests.support import assert_same, load_fixture

pytestmark = pytest.mark.regression

GRAPH = load_fixture("algorithms/graph.json")


@pytest.mark.parametrize("case", GRAPH["traversal"], ids=lambda c: c["name"])
def test_graph_traversal(case: dict[str, Any]) -> None:
    args = (case["n"], case["edges"], case["directed"], case["source"])
    assert_same(bfs(*args), case["bfs"], "bfs")
    assert_same(dfs(*args), case["dfs"], "dfs")


@pytest.mark.parametrize("case", GRAPH["shortest_path"], ids=lambda c: c["name"])
def test_graph_dijkstra(case: dict[str, Any]) -> None:
    distances = dijkstra(case["n"], case["edges"], case["directed"], case["source"])
    assert_same(distances, case["distances"], case["name"])


@pytest.mark.parametrize("case", GRAPH["topological"], ids=lambda c: c["name"])
def test_graph_topological_sort(case: dict[str, Any]) -> None:
    # Topological fixtures are always directed; the function takes no flag.
    assert_same(topological_sort_kahn(case["n"], case["edges"]), case["order"], case["name"])
