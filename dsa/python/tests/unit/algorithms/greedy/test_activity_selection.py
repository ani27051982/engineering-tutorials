"""Unit tests for :mod:`algorithms.greedy.activityselection`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.greedy.activityselection import activity_selection

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("activities", "expected"),
    [
        ([], []),
        ([[2, 5]], [0]),
        ([[1, 4], [3, 5], [0, 6], [5, 7], [8, 9]], [0, 3, 4]),
        ([[1, 3], [3, 5], [5, 7]], [0, 1, 2]),  # touching is compatible
        ([[1, 3], [0, 3], [3, 3], [2, 3]], [1, 2]),  # tie-break (finish, start, index)
        ([[0, 10], [1, 2], [3, 4]], [1, 2]),  # earliest finish, not earliest start
        ([[-5, -3], [-3, 0], [-4, 1]], [0, 1]),  # negative times
        ([[2, 2], [2, 2], [1, 2]], [2, 0, 1]),  # zero-length activities
    ],
)
def test_activity_selection(activities: list[list[int]], expected: list[int]) -> None:
    assert activity_selection(activities) == expected


def test_activity_selection_rejects_start_after_finish() -> None:
    with pytest.raises(ValueError):
        activity_selection([[1, 2], [5, 4]])


def test_chosen_activities_do_not_overlap() -> None:
    acts = [[i % 7, i % 7 + (i * 3) % 5] for i in range(40)]
    chosen = activity_selection(acts)
    for a, b in zip(chosen, chosen[1:]):
        assert acts[b][0] >= acts[a][1]


def test_input_is_not_mutated() -> None:
    acts = [[3, 4], [1, 2]]
    activity_selection(acts)
    assert acts == [[3, 4], [1, 2]]
