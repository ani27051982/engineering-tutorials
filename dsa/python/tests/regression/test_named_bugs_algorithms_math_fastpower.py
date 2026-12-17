"""Named regressions for fast modular exponentiation.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.math.fastpower import fast_power

pytestmark = pytest.mark.regression


def test_fast_power_normalises_a_negative_base() -> None:
    """Without normalising, (-2)^3 mod 5 comes out as -3 in languages where % keeps the sign."""
    assert fast_power(-2, 3, 5) == 2


def test_fast_power_with_modulus_one_is_zero() -> None:
    """Starting the result at 1 instead of 1 % mod returns 1 for exp = 0, mod = 1."""
    assert fast_power(5, 0, 1) == 0
    assert fast_power(0, 0, 1) == 0
