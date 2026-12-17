"""Unit tests for :mod:`algorithms.backtracking.permutations`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import math

import pytest

from algorithms.backtracking.permutations import permutations

pytestmark = pytest.mark.unit


def test_empty_and_single() -> None:
    assert permutations([]) == [[]]
    assert permutations([4]) == [[4]]


def test_order_follows_positions_not_values() -> None:
    assert permutations([3, 1, 2]) == [[3, 1, 2], [3, 2, 1], [1, 3, 2], [1, 2, 3], [2, 3, 1], [2, 1, 3]]


def test_duplicates_are_not_merged() -> None:
    result = permutations([1, 1, 2])
    assert len(result) == 6
    assert result.count([1, 1, 2]) == 2


@pytest.mark.parametrize("n", range(6))
def test_matches_itertools_order(n: int) -> None:
    items = [10 - i for i in range(n)]
    result = permutations(items)
    assert len(result) == math.factorial(n)
    assert result == [list(p) for p in itertools.permutations(items)]


def test_input_is_not_mutated_and_results_are_independent() -> None:
    items = [1, 2, 3]
    result = permutations(items)
    result[0].append(99)
    assert items == [1, 2, 3]
    assert result[1] == [1, 3, 2]
