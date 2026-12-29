"""Named regressions for job sequencing.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.greedy.jobsequencing import job_sequencing

pytestmark = pytest.mark.regression


def test_job_sequencing_uses_the_latest_free_slot() -> None:
    """Earliest-free-slot puts 'a' (deadline 2) in slot 1 and loses 'b' (50): profit 100 instead of 150."""
    result = job_sequencing([("a", 2, 100), ("b", 1, 50)])
    assert result == {"profit": 150, "count": 2, "schedule": ["b", "a"]}


def test_job_sequencing_deadline_one_maps_to_slot_one() -> None:
    """A 0-indexed slot array with deadline d scanning d-1..1 leaves deadline-1 jobs nowhere."""
    assert job_sequencing([("x", 1, 5)]) == {"profit": 5, "count": 1, "schedule": ["x"]}
