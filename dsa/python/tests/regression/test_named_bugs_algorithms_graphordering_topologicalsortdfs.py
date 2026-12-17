"""Named regressions: DFS topological sort (reversal, cycle detection, recursion depth).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import sys

import pytest

from algorithms.graphordering.topologicalsortdfs import topological_sort_dfs
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def run(name: str) -> None:
    """Replay the ``topological`` fixture case called ``name`` against the DFS version."""
    case = core_named_case("graphordering", "topological", name)
    assert topological_sort_dfs(case["n"], case["edges"]) == case["dfs"], name


def test_topological_dfs_forgets_to_reverse_post_order() -> None:
    """The post-order itself lists every vertex AFTER its successors."""
    run("chain")
    run("no edges")


def test_topological_dfs_misses_cycle_via_visited_flag_only() -> None:
    """Without the GREY colour a back edge looks like an edge to a finished vertex."""
    run("cycle not reachable from 0")
    run("self-loop is a cycle")


def test_topological_dfs_on_long_chain_does_not_hit_recursion_limit() -> None:
    """A literally recursive DFS raises RecursionError on a chain longer than ~1000 vertices."""
    n = max(10_000, sys.getrecursionlimit() * 5)
    assert topological_sort_dfs(n, [[v, v + 1] for v in range(n - 1)]) == list(range(n))
