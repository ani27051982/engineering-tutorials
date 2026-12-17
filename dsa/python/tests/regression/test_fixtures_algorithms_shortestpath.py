"""Regression: algorithms/shortestpath.json (Dijkstra, Bellman-Ford, Floyd-Warshall, A* on a grid).

Replaces the pre-expansion ``graph.json`` shortest-path test: the first cases of
``dijkstra`` are copied from it unchanged. ``null`` in Bellman-Ford and
Floyd-Warshall results is Python ``None``; ``"error"`` means the call must raise.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

import pytest

from algorithms.shortestpath.astar import astar_grid
from algorithms.shortestpath.bellmanford import bellman_ford
from algorithms.shortestpath.dijkstra import dijkstra
from algorithms.shortestpath.floydwarshall import floyd_warshall
from tests.support import ERROR, assert_same, load_fixture

pytestmark = pytest.mark.regression

SHORTESTPATH = load_fixture("algorithms/shortestpath.json")


def core_cases(key: str) -> list[Any]:
    """``pytest.param(case, id=name)`` for every case under ``key`` (non-empty)."""
    assert SHORTESTPATH[key], f"shortestpath.json has no {key}"
    return [pytest.param(case, id=case["name"]) for case in SHORTESTPATH[key]]


def check(call: Callable[[], object], expected: object, context: str) -> None:
    """Assert ``call()`` returns ``expected``, or raises when ``expected`` is ``"error"``."""
    if expected == ERROR:
        with pytest.raises((ValueError, IndexError)):
            call()
    else:
        assert_same(call(), expected, context)


@pytest.mark.parametrize("case", core_cases("dijkstra"))
def test_shortestpath_dijkstra(case: dict[str, Any]) -> None:
    args = (case["n"], case["edges"], case["directed"], case["source"])
    check(lambda: dijkstra(*args), case["distances"], case["name"])


@pytest.mark.parametrize("case", core_cases("bellman_ford"))
def test_shortestpath_bellman_ford(case: dict[str, Any]) -> None:
    args = (case["n"], case["edges"], case["directed"], case["source"])
    check(lambda: bellman_ford(*args), case["distances"], case["name"])


@pytest.mark.parametrize("case", core_cases("floyd_warshall"))
def test_shortestpath_floyd_warshall(case: dict[str, Any]) -> None:
    check(lambda: floyd_warshall(case["n"], case["edges"], case["directed"]), case["expected"], case["name"])


@pytest.mark.parametrize("case", core_cases("astar"))
def test_shortestpath_astar_grid(case: dict[str, Any]) -> None:
    check(lambda: astar_grid(case["grid"], case["start"], case["goal"]), case["expected"], case["name"])
