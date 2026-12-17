"""Integration: backtracking subsets, bitmask subsets and permutations describe the same sets.

* Both subset generators produce the same 2^n subsets (only the order differs);
* every n-queens solution is a permutation of 0..n-1, and filtering all permutations by
  the diagonal rule finds exactly the n-queens solutions, in the same order.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools

import pytest

from algorithms.backtracking.nqueens import n_queens_solutions
from algorithms.backtracking.permutations import permutations
from algorithms.backtracking.subsets import subsets
from algorithms.bitmanipulation.bitmasksubsets import bitmask_subsets
from algorithms.bitmanipulation.countsetbits import count_set_bits
from tests.support import random_int_lists

pytestmark = pytest.mark.integration


@pytest.mark.parametrize("items", random_int_lists(seed=303, count=30, low=-5, high=5, max_len=10))
def test_backtracking_and_bitmask_subsets_agree(items: list[int]) -> None:
    by_backtracking = subsets(items)
    by_mask = bitmask_subsets(items)
    assert len(by_backtracking) == len(by_mask) == 2 ** len(items)
    assert sorted(by_backtracking) == sorted(by_mask)


def test_bitmask_subset_sizes_are_popcounts() -> None:
    items = list(range(8))
    for mask, subset in enumerate(bitmask_subsets(items)):
        assert len(subset) == count_set_bits(mask)


@pytest.mark.parametrize("n", range(7))
def test_n_queens_are_the_diagonal_safe_permutations(n: int) -> None:
    def safe(cols: list[int]) -> bool:
        return all(abs(cols[a] - cols[b]) != b - a for a, b in itertools.combinations(range(len(cols)), 2))

    assert n_queens_solutions(n) == [p for p in permutations(list(range(n))) if safe(p)]
