"""Named regression: the bipartite check must look at every component.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.graphtraversal.bipartitecheck import bipartite_coloring, is_bipartite
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_bipartite_check_ignores_other_components() -> None:
    """Colouring only from vertex 0 misses an odd cycle in a later component."""
    case = core_named_case("graphtraversal", "bipartite", "odd cycle in second component")
    assert is_bipartite(case["n"], case["edges"]) is case["expected"] is False
    assert bipartite_coloring(case["n"], case["edges"]) == case["coloring"] == []
