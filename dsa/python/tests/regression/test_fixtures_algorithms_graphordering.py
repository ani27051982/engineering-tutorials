"""Regression: algorithms/graphordering.json (topological sorts, strongly connected components).

Replaces the pre-expansion ``graph.json`` topological test: the first cases of
``topological`` are copied from it, with the field ``order`` renamed ``kahn``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

import pytest

from algorithms.graphordering.kosaraju import kosaraju
from algorithms.graphordering.tarjan import tarjan
from algorithms.graphordering.topologicalsortdfs import topological_sort_dfs
from algorithms.graphordering.topologicalsortkahn import topological_sort_kahn
from tests.support import ERROR, assert_same, load_fixture

pytestmark = pytest.mark.regression

GRAPHORDERING = load_fixture("algorithms/graphordering.json")


def core_cases(key: str) -> list[Any]:
    """``pytest.param(case, id=name)`` for every case under ``key`` (non-empty)."""
    assert GRAPHORDERING[key], f"graphordering.json has no {key}"
    return [pytest.param(case, id=case["name"]) for case in GRAPHORDERING[key]]


def check(call: Callable[[], object], expected: object, context: str) -> None:
    """Assert ``call()`` returns ``expected``, or raises when ``expected`` is ``"error"``."""
    if expected == ERROR:
        with pytest.raises((ValueError, IndexError)):
            call()
    else:
        assert_same(call(), expected, context)


@pytest.mark.parametrize("case", core_cases("topological"))
def test_graphordering_topological_sorts(case: dict[str, Any]) -> None:
    check(lambda: topological_sort_kahn(case["n"], case["edges"]), case["kahn"], "kahn " + case["name"])
    check(lambda: topological_sort_dfs(case["n"], case["edges"]), case["dfs"], "dfs " + case["name"])


@pytest.mark.parametrize("case", core_cases("strongly_connected_components"))
def test_graphordering_strongly_connected_components(case: dict[str, Any]) -> None:
    check(lambda: kosaraju(case["n"], case["edges"]), case["expected"], "kosaraju " + case["name"])
    check(lambda: tarjan(case["n"], case["edges"]), case["expected"], "tarjan " + case["name"])
