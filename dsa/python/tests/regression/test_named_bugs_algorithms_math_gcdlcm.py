"""Named regressions for gcd and lcm.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.math.gcdlcm import gcd, lcm

pytestmark = pytest.mark.regression


def test_gcd_is_never_negative() -> None:
    """% of negatives (sign of the dividend in C/Java/Go/JS) can leave a negative gcd."""
    assert gcd(-12, 18) == 6
    assert gcd(12, -18) == 6


def test_lcm_divides_before_multiplying() -> None:
    """a * b / gcd overflows 32 bits here even though the answer fits in 64 bits."""
    assert lcm(123456, 789012) == 8117355456


def test_lcm_of_zeros_does_not_divide_by_zero() -> None:
    """gcd(0, 0) = 0, so |a| // gcd raises ZeroDivisionError without the zero check."""
    assert lcm(0, 0) == 0
