"""Unit tests for :mod:`algorithms.sorting.selectionsort`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.sorting.selectionsort import selection_sort
from tests.support import SORT_EDGE_CASES, random_int_lists

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("values", SORT_EDGE_CASES, ids=repr)
def test_sorts_small_inputs(values: list[int]) -> None:
    assert selection_sort(values) == sorted(values)


def test_does_not_mutate_input() -> None:
    values = [3, 1, 2]
    result = selection_sort(values)
    assert values == [3, 1, 2]
    assert result is not values


def test_random_inputs() -> None:
    for values in random_int_lists(seed=1234):  # seeded: failures are reproducible
        assert selection_sort(values) == sorted(values)


class Card:
    """Compared by rank only, so the suit reveals how equal ranks were moved."""

    def __init__(self, rank: int, suit: str) -> None:
        self.rank, self.suit = rank, suit

    def __lt__(self, other: Card) -> bool:
        return self.rank < other.rank


def test_is_not_stable_long_swap_jumps_over_equal_key() -> None:
    # Documented behaviour: [2a, 2b, 1] -> swap 1 to the front -> [1, 2b, 2a].
    cards = [Card(2, "a"), Card(2, "b"), Card(1, "c")]
    assert [c.suit for c in selection_sort(cards)] == ["c", "b", "a"]


def test_picks_first_minimum_on_ties() -> None:
    # The first 1 (suit "b") must be swapped to the front, not the later one.
    cards = [Card(3, "a"), Card(1, "b"), Card(1, "c")]
    assert [c.suit for c in selection_sort(cards)][0] == "b"
