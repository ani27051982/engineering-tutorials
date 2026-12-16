"""Unit tests for :mod:`algorithms.dynamicprogramming`."""

from __future__ import annotations

import pytest

from algorithms.dynamicprogramming import (
    coin_change,
    fibonacci,
    fibonacci_bottom_up,
    fibonacci_memo,
    knapsack,
    lcs,
)

pytestmark = pytest.mark.unit

FIRST_FIBS = [0, 1, 1, 2, 3, 5, 8, 13, 21, 34, 55]


@pytest.mark.parametrize("fib", [fibonacci, fibonacci_memo, fibonacci_bottom_up], ids=lambda f: f.__name__)
def test_fibonacci_small_values(fib: object) -> None:
    assert [fib(n) for n in range(len(FIRST_FIBS))] == FIRST_FIBS  # type: ignore[operator]


def test_fibonacci_variants_agree_and_are_exact() -> None:
    for n in range(91):
        assert fibonacci_memo(n) == fibonacci_bottom_up(n)
    assert fibonacci(70) == 190392490709135


@pytest.mark.parametrize("fib", [fibonacci, fibonacci_memo, fibonacci_bottom_up], ids=lambda f: f.__name__)
def test_fibonacci_rejects_negative(fib: object) -> None:
    with pytest.raises(ValueError):
        fib(-1)  # type: ignore[operator]


@pytest.mark.parametrize(
    ("coins", "amount", "expected"),
    [([1, 2, 5], 11, 3), ([2], 3, -1), ([1], 0, 0), ([1, 3, 4], 6, 2), ([5, 10], 1, -1), ([], 0, 0), ([], 3, -1)],
)
def test_coin_change(coins: list[int], amount: int, expected: int) -> None:
    assert coin_change(coins, amount) == expected


def test_coin_change_rejects_bad_input() -> None:
    with pytest.raises(ValueError):
        coin_change([1], -1)
    with pytest.raises(ValueError):
        coin_change([0, 1], 3)


@pytest.mark.parametrize(
    ("a", "b", "expected"),
    [("abcde", "ace", 3), ("abc", "def", 0), ("", "abc", 0), ("AGGTAB", "GXTXAYB", 4), ("same", "same", 4)],
)
def test_lcs(a: str, b: str, expected: int) -> None:
    assert lcs(a, b) == expected
    assert lcs(b, a) == expected  # LCS is symmetric


@pytest.mark.parametrize(
    ("weights", "values", "capacity", "expected"),
    [
        ([1, 3, 4, 5], [1, 4, 5, 7], 7, 9),
        ([10, 20, 30], [60, 100, 120], 50, 220),
        ([5], [10], 4, 0),
        ([], [], 10, 0),
        ([2, 2, 2], [3, 3, 3], 6, 9),
    ],
)
def test_knapsack(weights: list[int], values: list[int], capacity: int, expected: int) -> None:
    assert knapsack(weights, values, capacity) == expected


def test_knapsack_takes_each_item_at_most_once() -> None:
    # An unbounded knapsack would take the 1-weight item 10 times (value 50).
    assert knapsack([1], [5], 10) == 5


def test_knapsack_rejects_bad_input() -> None:
    with pytest.raises(ValueError):
        knapsack([1, 2], [1], 3)
    with pytest.raises(ValueError):
        knapsack([1], [1], -1)
