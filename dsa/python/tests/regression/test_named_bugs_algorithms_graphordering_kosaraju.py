"""Named regression: Kosaraju's second pass must run on the TRANSPOSED graph.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.graphordering.kosaraju import kosaraju
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_kosaraju_second_pass_on_original_graph() -> None:
    """On the original graph the second search leaks into downstream components."""
    case = core_named_case("graphordering", "strongly_connected_components", "classic")
    assert kosaraju(case["n"], case["edges"]) == case["expected"]
