"""Unit tests for :mod:`algorithms.twopointers.containerwithmostwater`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.twopointers.containerwithmostwater import max_area

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("heights", "expected"),
    [([1, 8, 6, 2, 5, 4, 8, 3, 7], 49), ([1, 1], 1), ([4, 3, 2, 1, 4], 16), ([1, 2, 1], 2), ([2], 0), ([], 0)],
)
def test_max_area(heights: list[int], expected: int) -> None:
    assert max_area(heights) == expected
