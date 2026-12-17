"""Named regressions for single number.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.bitmanipulation.singlenumber import single_number

pytestmark = pytest.mark.regression


def test_single_number_does_not_xor_the_first_element_twice() -> None:
    """Starting acc at nums[0] and then XOR-ing every element cancels nums[0] when it is the answer."""
    assert single_number([5, 2, 2]) == 5
    assert single_number([9]) == 9
