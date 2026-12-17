"""Named regressions for job sequencing.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.greedy.jobsequencing import job_sequencing

pytestmark = pytest.mark.regression


def test_job_sequencing_uses_the_latest_free_slot() -> None:
    """Earliest-free-slot puts 'a' (deadline 4) in slot 1 and loses 'c' (40): profit 30 + 20 instead of 60."""
    result = job_sequencing([("a", 4, 20), ("b", 1, 10), ("c", 1, 40), ("d", 1, 30)])
    assert result == {"profit": 60, "count": 2, "schedule": ["c", "a"]}


def test_job_sequencing_deadline_one_maps_to_slot_one() -> None:
    """A 0-indexed slot array with deadline d scanning d-1..1 leaves deadline-1 jobs nowhere."""
    assert job_sequencing([("x", 1, 5)]) == {"profit": 5, "count": 1, "schedule": ["x"]}
