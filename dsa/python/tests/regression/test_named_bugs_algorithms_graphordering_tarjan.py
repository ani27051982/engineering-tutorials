"""Named regression: Tarjan's low-link may only use vertices still on the stack.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import sys

import pytest

from algorithms.graphordering.tarjan import tarjan
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_tarjan_low_link_uses_vertices_not_on_stack() -> None:
    """Using index[v] of a vertex in a finished SCC glues separate components together."""
    for name in ("two cycles joined one way", "components discovered from high vertex"):
        case = core_named_case("graphordering", "strongly_connected_components", name)
        assert tarjan(case["n"], case["edges"]) == case["expected"], name


def test_tarjan_on_long_cycle_does_not_hit_recursion_limit() -> None:
    """A literally recursive Tarjan raises RecursionError on a cycle longer than ~1000 vertices."""
    n = max(10_000, sys.getrecursionlimit() * 5)
    assert tarjan(n, [[v, (v + 1) % n] for v in range(n)]) == [list(range(n))]
