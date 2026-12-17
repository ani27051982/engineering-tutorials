"""Unit tests for :mod:`algorithms.math.modularinverse`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math

import pytest

from algorithms.math.modularinverse import mod_inverse

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(("a", "m", "expected"), [(3, 11, 4), (-3, 11, 7), (10, 17, 12), (1, 2, 1), (14, 11, 4), (7, 26, 15)])
def test_mod_inverse(a: int, m: int, expected: int) -> None:
    assert mod_inverse(a, m) == expected


def test_every_coprime_value_has_its_inverse_in_range() -> None:
    for m in range(2, 60):
        for a in range(-m, 2 * m):
            if math.gcd(a, m) == 1:
                x = mod_inverse(a, m)
                assert 1 <= x < m
                assert (a * x) % m == 1
                assert x == pow(a, -1, m)


@pytest.mark.parametrize(("a", "m"), [(2, 4), (0, 7), (14, 7), (3, 1), (3, 0), (3, -5)])
def test_rejects_missing_inverse_or_bad_modulus(a: int, m: int) -> None:
    with pytest.raises(ValueError):
        mod_inverse(a, m)
