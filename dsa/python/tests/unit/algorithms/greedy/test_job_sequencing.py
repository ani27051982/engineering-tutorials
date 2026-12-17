"""Unit tests for :mod:`algorithms.greedy.jobsequencing`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.greedy.jobsequencing import job_sequencing

pytestmark = pytest.mark.unit


def test_classic() -> None:
    jobs = [("a", 2, 100), ("b", 1, 19), ("c", 2, 27), ("d", 1, 25), ("e", 3, 15)]
    assert job_sequencing(jobs) == {"profit": 142, "count": 3, "schedule": ["c", "a", "e"]}


def test_empty() -> None:
    assert job_sequencing([]) == {"profit": 0, "count": 0, "schedule": []}


def test_latest_free_slot_keeps_early_slots_for_tight_jobs() -> None:
    jobs = [("a", 4, 20), ("b", 1, 10), ("c", 1, 40), ("d", 1, 30)]
    assert job_sequencing(jobs) == {"profit": 60, "count": 2, "schedule": ["c", "a"]}


def test_profit_ties_keep_input_order() -> None:
    jobs = [("a", 2, 10), ("b", 2, 10), ("c", 2, 10)]
    assert job_sequencing(jobs) == {"profit": 20, "count": 2, "schedule": ["b", "a"]}


def test_zero_profit_job_is_scheduled_when_free() -> None:
    assert job_sequencing([("a", 1, 0), ("b", 2, 5)])["schedule"] == ["a", "b"]


def test_accepts_lists_as_jobs() -> None:
    assert job_sequencing([["x", 1, 5]])["profit"] == 5  # type: ignore[list-item]


@pytest.mark.parametrize("jobs", [[("a", 0, 5)], [("a", -1, 5)], [("a", 1, -5)], [("a", 1, 1), ("b", 0, 1)]])
def test_rejects_bad_jobs(jobs: list[tuple[str, int, int]]) -> None:
    with pytest.raises(ValueError):
        job_sequencing(jobs)
