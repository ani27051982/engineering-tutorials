"""Named regressions for Strassen multiplication.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.divideandconquer.strassen import strassen

pytestmark = pytest.mark.regression


def test_strassen_strips_the_padding() -> None:
    """3x3 operands are padded to 4x4; forgetting to cut back returns a 4x4 result."""
    m = [[1, 2, 3], [4, 5, 6], [7, 8, 9]]
    result = strassen(m, m)
    assert result == [[30, 36, 42], [66, 81, 96], [102, 126, 150]]


def test_strassen_c22_signs() -> None:
    """C22 = M1 - M2 + M3 + M6; a sign slip shows up in the bottom-right entry."""
    assert strassen([[1, 2], [3, 4]], [[5, 6], [7, 8]]) == [[19, 22], [43, 50]]
