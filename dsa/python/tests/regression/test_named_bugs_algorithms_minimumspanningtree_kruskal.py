"""Named regressions: Kruskal's tie order and self-loops.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.minimumspanningtree.kruskal import kruskal
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_kruskal_unstable_sort_on_ties() -> None:
    """An unstable sort by weight picks a different (equally cheap) edge among ties."""
    case = core_named_case("minimumspanningtree", "mst", "ties keep input order in kruskal")
    assert kruskal(case["n"], case["edges"]) == case["kruskal_edges"]


def test_mst_accepts_negative_self_loop() -> None:
    """A negative self-loop is the 'cheapest' edge but always closes a cycle."""
    case = core_named_case("minimumspanningtree", "mst", "self-loop ignored")
    result = kruskal(case["n"], case["edges"])
    assert result == case["kruskal_edges"]
    assert all(u != v for u, v, _ in result)
