"""Named regressions for the modular inverse.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.math.modularinverse import mod_inverse

pytestmark = pytest.mark.regression


def test_mod_inverse_normalises_the_coefficient() -> None:
    """Returning the raw Bezout coefficient gives -4 for -3 mod 11 instead of 7."""
    assert mod_inverse(-3, 11) == 7


def test_mod_inverse_fails_when_no_inverse_exists() -> None:
    """Returning 0 or 1 for 2 mod 4 hides that no inverse exists."""
    with pytest.raises(ValueError):
        mod_inverse(2, 4)
