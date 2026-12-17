"""Named regressions: cycle detection in directed and undirected multigraphs.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import sys

import pytest

from algorithms.graphtraversal.cycledetection import has_cycle
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def run(name: str) -> None:
    """Replay the ``cycle_detection`` fixture case called ``name``."""
    case = core_named_case("graphtraversal", "cycle_detection", name)
    assert has_cycle(case["n"], case["edges"], case["directed"]) is case["expected"], name


def test_undirected_cycle_check_counts_parent_edge() -> None:
    """Not skipping the arrival edge reports every undirected edge as a cycle."""
    run("undirected single edge is not a cycle")


def test_undirected_cycle_check_skips_parallel_edge() -> None:
    """Skipping every edge back to the parent VERTEX misses the 2-cycle of parallel edges."""
    run("undirected parallel edges")


def test_directed_cycle_check_uses_visited_not_on_stack() -> None:
    """A single visited flag mistakes an edge to a finished (BLACK) vertex for a back edge."""
    run("directed diamond is acyclic")
    run("directed cross edge to finished vertex")


def test_cycle_check_only_from_vertex_zero() -> None:
    """Starting the DFS only at vertex 0 misses cycles in other components."""
    run("directed cycle not reachable from 0")
    run("undirected cycle in second component")


def test_cycle_check_on_long_path_does_not_hit_recursion_limit() -> None:
    """A literally recursive DFS raises RecursionError on a path longer than ~1000 vertices."""
    n = max(10_000, sys.getrecursionlimit() * 5)
    path = [[v, v + 1] for v in range(n - 1)]
    assert has_cycle(n, path, directed=True) is False
    assert has_cycle(n, path, directed=False) is False
