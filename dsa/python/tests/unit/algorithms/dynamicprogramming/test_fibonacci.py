"""Unit tests for :mod:`algorithms.dynamicprogramming.fibonacci`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable

import pytest

from algorithms.dynamicprogramming.fibonacci import (
    fibonacci,
    fibonacci_bottom_up,
    fibonacci_memo,
)

pytestmark = pytest.mark.unit

FIRST_FIBS = [0, 1, 1, 2, 3, 5, 8, 13, 21, 34, 55]
VARIANTS: list[Callable[[int], int]] = [fibonacci, fibonacci_memo, fibonacci_bottom_up]


@pytest.mark.parametrize("fib", VARIANTS, ids=lambda f: f.__name__)
def test_fibonacci_small_values(fib: Callable[[int], int]) -> None:
    assert [fib(n) for n in range(len(FIRST_FIBS))] == FIRST_FIBS


def test_fibonacci_variants_agree_and_are_exact() -> None:
    for n in range(91):
        assert fibonacci_memo(n) == fibonacci_bottom_up(n)
    assert fibonacci(70) == 190392490709135


@pytest.mark.parametrize("fib", VARIANTS, ids=lambda f: f.__name__)
def test_fibonacci_rejects_negative(fib: Callable[[int], int]) -> None:
    with pytest.raises(ValueError):
        fib(-1)
