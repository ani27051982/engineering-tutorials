"""Unit tests for :mod:`algorithms.backtracking.subsets`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.backtracking.subsets import subsets

pytestmark = pytest.mark.unit


def test_empty_and_single() -> None:
    assert subsets([]) == [[]]
    assert subsets([7]) == [[], [7]]


def test_pre_order() -> None:
    assert subsets([1, 2, 3]) == [[], [1], [1, 2], [1, 2, 3], [1, 3], [2], [2, 3], [3]]


def test_keeps_input_order_and_duplicates() -> None:
    assert subsets([2, 1]) == [[], [2], [2, 1], [1]]
    assert subsets([1, 1]) == [[], [1], [1, 1], [1]]


@pytest.mark.parametrize("n", range(8))
def test_size_is_two_to_the_n(n: int) -> None:
    result = subsets(list(range(n)))
    assert len(result) == 2**n
    assert len({tuple(s) for s in result}) == 2**n


def test_results_are_independent_copies() -> None:
    result = subsets([1, 2])
    result[0].append(5)
    assert result[1] == [1]
