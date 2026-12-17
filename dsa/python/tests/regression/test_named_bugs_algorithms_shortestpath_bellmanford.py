"""Named regressions: Bellman-Ford relaxation rules and negative-cycle reporting.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.shortestpath.bellmanford import bellman_ford
from tests.regression.core_named_case import core_named_case
from tests.support import ERROR

pytestmark = pytest.mark.regression


def run(name: str) -> None:
    """Replay the ``bellman_ford`` fixture case called ``name``."""
    case = core_named_case("shortestpath", "bellman_ford", name)
    args = (case["n"], case["edges"], case["directed"], case["source"])
    if case["distances"] == ERROR:
        with pytest.raises(ValueError):
            bellman_ford(*args)
    else:
        assert bellman_ford(*args) == case["distances"], name


def test_bellman_ford_relaxes_from_unreachable_vertex() -> None:
    """'infinity + negative weight' looks like an improvement and reports a phantom cycle."""
    run("negative cycle unreachable")


def test_bellman_ford_single_pass() -> None:
    """One round is only enough when edges happen to be listed in path order."""
    run("edges listed backwards need several passes")


def test_bellman_ford_undirected_negative_edge_not_reported() -> None:
    """An undirected negative edge u-v is the negative cycle u -> v -> u."""
    run("undirected negative edge is a negative cycle")
