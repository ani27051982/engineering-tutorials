"""Named regressions for the power-of-two check.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.bitmanipulation.poweroftwo import is_power_of_two

pytestmark = pytest.mark.regression


def test_zero_is_not_a_power_of_two() -> None:
    """n & (n - 1) == 0 alone says 0 is a power of two."""
    assert is_power_of_two(0) is False


def test_most_negative_32_bit_value_is_not_a_power_of_two() -> None:
    """-2^31 has a single set bit in 32-bit two's complement; the n > 0 check must come first."""
    assert is_power_of_two(-(2**31)) is False
