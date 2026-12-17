"""Named regression: Floyd-Warshall's k loop must be the outermost.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.shortestpath.floydwarshall import floyd_warshall
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_floyd_warshall_k_loop_not_outermost() -> None:
    """With k inside, d[i][k] is read before it is final and some distances stay too long."""
    for name in ("classic directed", "undirected"):
        case = core_named_case("shortestpath", "floyd_warshall", name)
        assert floyd_warshall(case["n"], case["edges"], case["directed"]) == case["expected"], name
    # A chain listed so that every shortest path needs a later intermediate vertex.
    edges = [[3, 2, 1], [2, 1, 1], [1, 0, 1]]
    assert floyd_warshall(4, edges, directed=True)[3] == [3, 2, 1, 0]
