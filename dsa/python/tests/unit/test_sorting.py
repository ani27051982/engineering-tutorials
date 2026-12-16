"""Unit tests for :mod:`algorithms.sorting`."""

from __future__ import annotations

import random
from collections.abc import Callable, Sequence

import pytest

from algorithms.sorting import (
    counting_sort,
    heap_sort,
    insertion_sort,
    merge_sort,
    quick_sort,
)

pytestmark = pytest.mark.unit

COMPARISON_SORTS: list[Callable[[Sequence[int]], list[int]]] = [insertion_sort, merge_sort, quick_sort, heap_sort]
ALL_SORTS = [*COMPARISON_SORTS, counting_sort]

CASES = [
    [],
    [1],
    [2, 1],
    [1, 2, 3, 4, 5],
    [5, 4, 3, 2, 1],
    [3, 1, 3, 2, 1, 3],
    [0, -5, 12, -1, 7, -5],
    [4, 4, 4, 4],
]


@pytest.mark.parametrize("sort", ALL_SORTS, ids=lambda f: f.__name__)
@pytest.mark.parametrize("values", CASES, ids=repr)
def test_sorts_small_inputs(sort: Callable[[Sequence[int]], list[int]], values: list[int]) -> None:
    assert sort(values) == sorted(values)


@pytest.mark.parametrize("sort", ALL_SORTS, ids=lambda f: f.__name__)
def test_does_not_mutate_input(sort: Callable[[Sequence[int]], list[int]]) -> None:
    values = [3, 1, 2]
    result = sort(values)
    assert values == [3, 1, 2]
    assert result is not values


@pytest.mark.parametrize("sort", ALL_SORTS, ids=lambda f: f.__name__)
def test_random_inputs(sort: Callable[[Sequence[int]], list[int]]) -> None:
    rng = random.Random(1234)  # seeded: failures are reproducible
    for _ in range(50):
        values = [rng.randint(-50, 50) for _ in range(rng.randint(0, 60))]
        assert sort(values) == sorted(values)


@pytest.mark.parametrize("sort", COMPARISON_SORTS, ids=lambda f: f.__name__)
def test_comparison_sorts_accept_strings_and_tuples(sort: Callable[[Sequence[object]], list[object]]) -> None:
    assert sort(["pear", "apple", "fig"]) == ["apple", "fig", "pear"]
    assert sort([(2, "b"), (1, "z"), (2, "a")]) == [(1, "z"), (2, "a"), (2, "b")]


class Card:
    """Compared by rank only, so the suit reveals the original order of equal ranks."""

    def __init__(self, rank: int, suit: str) -> None:
        self.rank, self.suit = rank, suit

    def __lt__(self, other: Card) -> bool:
        return self.rank < other.rank


@pytest.mark.parametrize("sort", [insertion_sort, merge_sort], ids=lambda f: f.__name__)
def test_stable_sorts_keep_equal_items_in_order(sort: Callable[[Sequence[Card]], list[Card]]) -> None:
    cards = [Card(2, "a"), Card(1, "b"), Card(2, "c"), Card(1, "d")]
    assert [c.suit for c in sort(cards)] == ["b", "d", "a", "c"]


def test_quick_sort_large_sorted_and_equal_inputs() -> None:
    assert quick_sort(list(range(5000))) == list(range(5000))
    assert quick_sort([7] * 5000) == [7] * 5000
