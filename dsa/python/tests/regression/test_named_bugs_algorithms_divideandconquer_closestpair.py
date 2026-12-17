"""Named regressions for closest pair.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.divideandconquer.closestpair import closest_pair

pytestmark = pytest.mark.regression


def test_closest_pair_returns_the_exact_squared_distance() -> None:
    """Returning the root distance gives 1.414... (a float) instead of 2."""
    result = closest_pair([[0, 0], [1, 1], [10, 10]])
    assert result == 2
    assert isinstance(result, int)


def test_closest_pair_checks_pairs_that_straddle_the_split() -> None:
    """Skipping the strip misses (10, 50)-(11, 50), split across the two halves."""
    points = [[0, 0], [1, 100], [2, 200], [3, 300], [10, 50], [11, 50], [20, 0], [21, 100], [22, 200]]
    assert closest_pair(points) == 1
