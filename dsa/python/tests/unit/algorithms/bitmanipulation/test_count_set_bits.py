"""Unit tests for :mod:`algorithms.bitmanipulation.countsetbits`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.bitmanipulation.countsetbits import count_set_bits

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(("n", "expected"), [(0, 0), (1, 1), (2, 1), (7, 3), (13, 3), (255, 8), (2**30, 1), (2**31 - 1, 31)])
def test_count_set_bits(n: int, expected: int) -> None:
    assert count_set_bits(n) == expected


def test_matches_bin_count() -> None:
    for n in range(0, 5000, 7):
        assert count_set_bits(n) == bin(n).count("1")


@pytest.mark.parametrize("n", [-1, -(2**31), 2**31, 2**40])
def test_rejects_out_of_range(n: int) -> None:
    with pytest.raises(ValueError):
        count_set_bits(n)
