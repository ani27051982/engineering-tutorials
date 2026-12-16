"""Unit tests for :mod:`algorithms.searching.binarysearchonanswer`."""

from __future__ import annotations

import math

import pytest

from algorithms.searching.binarysearchonanswer import integer_sqrt

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("n", [0, 1, 2, 3, 4, 8, 9, 15, 16, 17, 99, 100, 10**12, 10**12 - 1])
def test_integer_sqrt(n: int) -> None:
    assert integer_sqrt(n) == math.isqrt(n)


def test_integer_sqrt_rejects_negative() -> None:
    with pytest.raises(ValueError):
        integer_sqrt(-1)
