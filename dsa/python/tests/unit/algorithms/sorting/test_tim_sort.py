"""Unit tests for :mod:`algorithms.sorting.timsort`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
from typing import Any

import pytest

from algorithms.sorting.timsort import MIN_RUN, tim_sort
from tests.support import SORT_EDGE_CASES, random_int_lists

pytestmark = pytest.mark.unit


@pytest.mark.parametrize("values", SORT_EDGE_CASES, ids=repr)
def test_sorts_small_inputs(values: list[int]) -> None:
    assert tim_sort(values) == sorted(values)


def test_does_not_mutate_input() -> None:
    values = [3, 1, 2]
    result = tim_sort(values)
    assert values == [3, 1, 2]
    assert result is not values


def test_random_inputs() -> None:
    for values in random_int_lists(seed=1234):  # seeded: failures are reproducible
        assert tim_sort(values) == sorted(values)


@pytest.mark.parametrize("n", [MIN_RUN - 1, MIN_RUN, MIN_RUN + 1, 2 * MIN_RUN, 1000])
def test_lengths_around_min_run(n: int) -> None:
    rng = random.Random(n)
    values = [rng.randint(-100, 100) for _ in range(n)]
    assert tim_sort(values) == sorted(values)


def test_sorted_reversed_and_organ_pipe_inputs() -> None:
    up = list(range(500))
    assert tim_sort(up) == up
    assert tim_sort(up[::-1]) == up
    assert tim_sort(up + up[::-1]) == sorted(up + up[::-1])


def test_many_runs_exercise_the_merge_stack() -> None:
    # 40 ascending runs of different lengths: many merges, deep enough stack.
    rng = random.Random(7)
    values: list[int] = []
    for _ in range(40):
        start = rng.randint(-1000, 1000)
        values.extend(range(start, start + rng.randint(1, 120)))
    assert tim_sort(values) == sorted(values)


def test_key_keeps_equal_keys_in_order_in_descending_runs() -> None:
    # [5a, 5b, 4c, 4d] is NOT strictly descending; reversing it would swap equals.
    records: list[list[Any]] = [[5, "a"], [5, "b"], [4, "c"], [4, "d"], [3, "e"]]
    assert tim_sort(records, key=lambda r: r[0]) == [[3, "e"], [4, "c"], [4, "d"], [5, "a"], [5, "b"]]


def test_key_stability_on_large_random_records() -> None:
    rng = random.Random(99)
    records = [[rng.randint(0, 9), i] for i in range(500)]
    assert tim_sort(records, key=lambda r: r[0]) == sorted(records, key=lambda r: r[0])
