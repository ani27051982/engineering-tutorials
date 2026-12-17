"""Unit tests for :mod:`algorithms.sorting.insertionsort`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.sorting.insertionsort import insertion_sort
from tests.support import SORT_EDGE_CASES, random_int_lists

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("values", SORT_EDGE_CASES, ids=repr)
def test_sorts_small_inputs(values: list[int]) -> None:
    assert insertion_sort(values) == sorted(values)


def test_does_not_mutate_input() -> None:
    values = [3, 1, 2]
    result = insertion_sort(values)
    assert values == [3, 1, 2]
    assert result is not values


def test_random_inputs() -> None:
    for values in random_int_lists(seed=1234):  # seeded: failures are reproducible
        assert insertion_sort(values) == sorted(values)


def test_accepts_strings_and_tuples() -> None:
    assert insertion_sort(["pear", "apple", "fig"]) == ["apple", "fig", "pear"]
    assert insertion_sort([(2, "b"), (1, "z"), (2, "a")]) == [(1, "z"), (2, "a"), (2, "b")]


class Card:
    """Compared by rank only, so the suit reveals the original order of equal ranks."""

    def __init__(self, rank: int, suit: str) -> None:
        self.rank, self.suit = rank, suit

    def __lt__(self, other: Card) -> bool:
        return self.rank < other.rank


def test_is_stable_keeps_equal_items_in_order() -> None:
    cards = [Card(2, "a"), Card(1, "b"), Card(2, "c"), Card(1, "d")]
    assert [c.suit for c in insertion_sort(cards)] == ["b", "d", "a", "c"]


def test_key_sorts_records_by_one_field_stably() -> None:
    records: list[list[Any]] = [[2, "z"], [1, "y"], [2, "x"], [1, "w"]]
    assert insertion_sort(records, key=lambda r: r[0]) == [[1, "y"], [1, "w"], [2, "z"], [2, "x"]]
