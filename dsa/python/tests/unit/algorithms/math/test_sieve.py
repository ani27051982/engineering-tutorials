"""Unit tests for :mod:`algorithms.math.sieve`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.math.sieve import sieve

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("n", "expected"),
    [(-5, []), (0, []), (1, []), (2, [2]), (3, [2, 3]), (10, [2, 3, 5, 7]), (30, [2, 3, 5, 7, 11, 13, 17, 19, 23, 29])],
)
def test_sieve(n: int, expected: list[int]) -> None:
    assert sieve(n) == expected


def test_includes_n_when_prime() -> None:
    assert sieve(97)[-1] == 97
    assert sieve(96)[-1] == 89


def test_matches_trial_division() -> None:
    def is_prime(k: int) -> bool:
        return k >= 2 and all(k % d for d in range(2, int(k**0.5) + 1))

    assert sieve(1000) == [k for k in range(1001) if is_prime(k)]
    assert len(sieve(100_000)) == 9592
