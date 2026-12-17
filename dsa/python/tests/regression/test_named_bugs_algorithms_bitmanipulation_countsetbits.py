"""Named regressions for counting set bits.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.bitmanipulation.countsetbits import count_set_bits

pytestmark = pytest.mark.regression


def test_count_set_bits_rejects_negative_input_instead_of_looping_forever() -> None:
    """n &= n - 1 (or an arithmetic shift loop) never reaches 0 for a negative n."""
    with pytest.raises(ValueError):
        count_set_bits(-1)
