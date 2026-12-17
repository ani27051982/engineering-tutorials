"""Named regression: Kahn's algorithm must use a FIFO queue.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.graphordering.topologicalsortkahn import topological_sort_kahn
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_kahn_uses_stack_instead_of_fifo_queue() -> None:
    """A stack still gives a valid order, but not the unique FIFO order every language agrees on."""
    for name in ("course schedule", "two sources, edge order matters"):
        case = core_named_case("graphordering", "topological", name)
        assert topological_sort_kahn(case["n"], case["edges"]) == case["kahn"], name
