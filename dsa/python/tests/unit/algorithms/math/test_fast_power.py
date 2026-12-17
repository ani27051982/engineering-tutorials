"""Unit tests for :mod:`algorithms.math.fastpower`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.math.fastpower import MAX_MOD, fast_power

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("base", "exp", "mod", "expected"),
    [
        (2, 10, 1000, 24),
        (3, 13, 7, 3),
        (-2, 3, 5, 2),
        (0, 0, 7, 1),
        (0, 0, 1, 0),
        (5, 0, 1, 0),
        (0, 5, 7, 0),
        (2**31 - 1, 2**31 - 1, MAX_MOD, pow(2**31 - 1, 2**31 - 1, MAX_MOD)),
    ],
)
def test_fast_power(base: int, exp: int, mod: int, expected: int) -> None:
    assert fast_power(base, exp, mod) == expected


def test_matches_builtin_pow() -> None:
    for base in range(-20, 21, 3):
        for exp in range(0, 40, 7):
            for mod in (1, 2, 13, 1000, MAX_MOD):
                assert fast_power(base, exp, mod) == pow(base, exp, mod)


@pytest.mark.parametrize(("base", "exp", "mod"), [(2, -1, 5), (2, 3, 0), (2, 3, -5), (2, 3, MAX_MOD + 1)])
def test_rejects_bad_arguments(base: int, exp: int, mod: int) -> None:
    with pytest.raises(ValueError):
        fast_power(base, exp, mod)
