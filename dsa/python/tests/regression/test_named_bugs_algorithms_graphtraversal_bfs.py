"""Named regressions: BFS marks on enqueue; DFS keeps the recursive neighbour order.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.graphtraversal.bfs import bfs
from algorithms.graphtraversal.dfs import dfs
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_bfs_marks_seen_on_dequeue() -> None:
    """Marking on dequeue enqueues a vertex several times and visits it twice."""
    for name in ("undirected cycle", "self-loop and parallel edges"):
        case = core_named_case("graphtraversal", "traversal", name)
        order = bfs(case["n"], case["edges"], case["directed"], case["source"])
        assert order == case["bfs"], name
        assert len(order) == len(set(order))


def test_iterative_dfs_visits_neighbours_in_reverse() -> None:
    """Pushing all neighbours on a stack in order visits them last-first, not the recursive order."""
    for name in ("dfs goes deep before wide", "directed: edge order decides"):
        case = core_named_case("graphtraversal", "traversal", name)
        assert dfs(case["n"], case["edges"], case["directed"], case["source"]) == case["dfs"], name
