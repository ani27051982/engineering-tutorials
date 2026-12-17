"""Named regressions: Prim must span every component and skip stale heap entries.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.minimumspanningtree.prim import prim
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_prim_only_spans_component_of_vertex_zero() -> None:
    """Growing only from vertex 0 drops every other component of a disconnected graph."""
    case = core_named_case("minimumspanningtree", "mst", "disconnected gives a forest")
    result = prim(case["n"], case["edges"])
    assert len(result) == case["edge_count"]
    assert sum(w for _, _, w in result) == case["total_weight"]


def test_prim_without_stale_entry_check_adds_vertex_twice() -> None:
    """Without skipping popped edges into the tree, a vertex is added twice (a cycle)."""
    for name in ("parallel edges keep the cheapest", "cheapest edge first found late by prim"):
        case = core_named_case("minimumspanningtree", "mst", name)
        result = prim(case["n"], case["edges"])
        targets = [v for _, v, _ in result]
        assert len(targets) == len(set(targets)), name
        assert sum(w for _, _, w in result) == case["total_weight"], name
        assert len(result) == case["edge_count"], name
