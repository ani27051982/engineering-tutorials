"""Regression: algorithms/graphtraversal.json (BFS, DFS, cycle detection, components, bipartite).

Replaces the pre-expansion ``graph.json`` traversal test: the first cases of
``traversal`` are copied from it unchanged. ``"error"`` means the call must
raise (``ValueError`` for a bad count, ``IndexError`` for a bad vertex).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

import pytest

from algorithms.graphtraversal.bfs import bfs
from algorithms.graphtraversal.bipartitecheck import bipartite_coloring, is_bipartite
from algorithms.graphtraversal.connectedcomponents import connected_components
from algorithms.graphtraversal.cycledetection import has_cycle
from algorithms.graphtraversal.dfs import dfs
from tests.support import ERROR, assert_same, load_fixture

pytestmark = pytest.mark.regression

GRAPHTRAVERSAL = load_fixture("algorithms/graphtraversal.json")


def core_cases(key: str) -> list[Any]:
    """``pytest.param(case, id=name)`` for every case under ``key`` (non-empty)."""
    assert GRAPHTRAVERSAL[key], f"graphtraversal.json has no {key}"
    return [pytest.param(case, id=case["name"]) for case in GRAPHTRAVERSAL[key]]


def check(call: Callable[[], object], expected: object, context: str) -> None:
    """Assert ``call()`` returns ``expected``, or raises when ``expected`` is ``"error"``."""
    if expected == ERROR:
        with pytest.raises((ValueError, IndexError)):
            call()
    else:
        assert_same(call(), expected, context)


@pytest.mark.parametrize("case", core_cases("traversal"))
def test_graphtraversal_bfs_and_dfs(case: dict[str, Any]) -> None:
    args = (case["n"], case["edges"], case["directed"], case["source"])
    check(lambda: bfs(*args), case["bfs"], "bfs " + case["name"])
    check(lambda: dfs(*args), case["dfs"], "dfs " + case["name"])


@pytest.mark.parametrize("case", core_cases("cycle_detection"))
def test_graphtraversal_has_cycle(case: dict[str, Any]) -> None:
    check(lambda: has_cycle(case["n"], case["edges"], case["directed"]), case["expected"], case["name"])


@pytest.mark.parametrize("case", core_cases("connected_components"))
def test_graphtraversal_connected_components(case: dict[str, Any]) -> None:
    check(lambda: connected_components(case["n"], case["edges"]), case["expected"], case["name"])


@pytest.mark.parametrize("case", core_cases("bipartite"))
def test_graphtraversal_bipartite(case: dict[str, Any]) -> None:
    check(lambda: is_bipartite(case["n"], case["edges"]), case["expected"], "is_bipartite " + case["name"])
    check(lambda: bipartite_coloring(case["n"], case["edges"]), case["coloring"], "coloring " + case["name"])
