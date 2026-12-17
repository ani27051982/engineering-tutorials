"""Named regression: A* must use an admissible heuristic and close cells on pop, not on push.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.shortestpath.astar import astar_grid
from tests.regression.core_named_case import core_named_case

pytestmark = pytest.mark.regression


def test_astar_inadmissible_heuristic_or_closed_too_early() -> None:
    """An overestimating heuristic, or closing a cell when first pushed, returns a longer path."""
    for name in ("heuristic points into a dead end", "long corridor"):
        case = core_named_case("shortestpath", "astar", name)
        assert astar_grid(case["grid"], case["start"], case["goal"]) == case["expected"], name
