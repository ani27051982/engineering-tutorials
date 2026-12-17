"""Named regressions for the matrix operations.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.matrix import Matrix

pytestmark = pytest.mark.regression


def test_spiral_single_row_or_column_not_repeated() -> None:
    """When one row (3x4) or one column (4x3) remains in the middle, it is walked once."""
    wide = Matrix([[1, 2, 3, 4], [5, 6, 7, 8], [9, 10, 11, 12]])
    assert wide.spiral_order() == [1, 2, 3, 4, 8, 12, 11, 10, 9, 5, 6, 7]
    tall = Matrix([[1, 2, 3], [4, 5, 6], [7, 8, 9], [10, 11, 12]])
    assert tall.spiral_order() == [1, 2, 3, 6, 9, 12, 11, 10, 7, 4, 5, 8]


def test_rotate_clockwise_rectangular_swaps_dimensions() -> None:
    """A 2x3 matrix rotates into a 3x2 one; the square-only in-place trick gets this wrong."""
    rotated = Matrix([[1, 2, 3], [4, 5, 6]]).rotate_clockwise()
    assert rotated.shape == (3, 2)
    assert rotated.to_rows() == [[4, 1], [5, 2], [6, 3]]


def test_multiply_checks_inner_dimensions() -> None:
    """(2x3).(2x3) is undefined: columns of the left must equal rows of the right."""
    a = Matrix([[1, 2, 3], [4, 5, 6]])
    with pytest.raises(ValueError):
        a.multiply(a)
    assert a.multiply(a.transpose()).to_rows() == [[14, 32], [32, 77]]
