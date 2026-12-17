"""Unit tests for :mod:`algorithms.math.gcdlcm`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math

import pytest

from algorithms.math.gcdlcm import gcd, lcm

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("a", "b", "g", "l"),
    [
        (12, 18, 6, 36),
        (0, 0, 0, 0),
        (7, 0, 7, 0),
        (0, -7, 7, 0),
        (-12, 18, 6, 36),
        (-12, -18, 6, 36),
        (17, 5, 1, 85),
        (123456, 789012, 12, 8117355456),
    ],
)
def test_gcd_and_lcm(a: int, b: int, g: int, l: int) -> None:  # noqa: E741
    assert gcd(a, b) == g
    assert lcm(a, b) == l


def test_matches_standard_library() -> None:
    for a in range(-30, 31, 3):
        for b in range(-25, 26, 5):
            assert gcd(a, b) == math.gcd(a, b)
            assert lcm(a, b) == math.lcm(a, b)
