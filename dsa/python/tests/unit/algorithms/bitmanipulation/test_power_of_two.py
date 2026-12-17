"""Unit tests for :mod:`algorithms.bitmanipulation.poweroftwo`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.bitmanipulation.poweroftwo import is_power_of_two

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("n", [1, 2, 4, 64, 1024, 2**30])
def test_powers_of_two(n: int) -> None:
    assert is_power_of_two(n) is True


@pytest.mark.parametrize("n", [0, -1, -2, -8, -(2**31), 3, 6, 12, 2**31 - 1, 2**30 + 1])
def test_non_powers(n: int) -> None:
    assert is_power_of_two(n) is False
