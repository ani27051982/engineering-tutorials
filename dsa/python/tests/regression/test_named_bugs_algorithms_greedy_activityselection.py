"""Named regressions for activity selection.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.greedy.activityselection import activity_selection

pytestmark = pytest.mark.regression


def test_activity_selection_sorts_by_finish_not_start() -> None:
    """Sorting by start picks the long [0, 10] and nothing else."""
    assert activity_selection([[0, 10], [1, 2], [3, 4]]) == [1, 2]


def test_activity_selection_allows_touching_activities() -> None:
    """A strict > makes [1, 3] and [3, 5] incompatible."""
    assert activity_selection([[1, 3], [3, 5]]) == [0, 1]


def test_activity_selection_returns_original_indices_with_full_tie_break() -> None:
    """Returning sorted positions, or ignoring the (start, index) tie-break, changes [1, 2]."""
    assert activity_selection([[1, 3], [0, 3], [3, 3], [2, 3]]) == [1, 2]
