"""Job sequencing with deadlines: most profitable first, each in the latest free slot.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence
from typing import TypedDict


class JobSchedule(TypedDict):
    """Result of :func:`job_sequencing`. A plain dict at run time, so it compares equal to the fixture."""

    profit: int
    count: int
    schedule: list[str]


def job_sequencing(jobs: Sequence[tuple[str, int, int]]) -> JobSchedule:
    """Schedule unit-length jobs ``(id, deadline, profit)`` to maximise the total profit.

    Time is split into unit slots ``1, 2, ..., max deadline``; slot ``t`` can hold one
    job whose ``deadline >= t``.

    Greedy rule: consider jobs by profit, highest first (ties: lower input index first),
    and put each in the **latest** free slot ``t <= deadline``; skip it if none is free.
    Using the latest slot keeps the earlier slots open for jobs with tighter deadlines
    (the earliest free slot would waste them). The accepted set has the maximum possible
    profit (the feasible job sets form a matroid, where greedy by weight is optimal).

    ``schedule`` lists the ids of filled slots in slot order (empty slots are skipped);
    ``count == len(schedule)``. Zero-profit jobs are scheduled when a slot is free.
    Triples may be tuples or three-element lists.

    Raises:
        ValueError: if any ``deadline < 1`` or ``profit < 0``.

    Complexity: O(n log n + n * D) time with this linear slot scan (D = max deadline),
    O(n + D) space. A disjoint-set "next free slot to the left" brings the scan to
    near O(1) per job.
    """
    for _, deadline, profit in jobs:
        if deadline < 1:
            raise ValueError("deadlines must be >= 1")
        if profit < 0:
            raise ValueError("profits must be >= 0")
    max_deadline = max((deadline for _, deadline, _ in jobs), default=0)
    slots: list[int | None] = [None] * (max_deadline + 1)  # slots[t] = job index; index 0 unused
    for i in sorted(range(len(jobs)), key=lambda i: (-jobs[i][2], i)):
        deadline = jobs[i][1]
        for t in range(deadline, 0, -1):  # latest free slot first
            if slots[t] is None:
                slots[t] = i
                break
    filled = [i for i in slots[1:] if i is not None]
    return {
        "profit": sum(jobs[i][2] for i in filled),
        "count": len(filled),
        "schedule": [jobs[i][0] for i in filled],
    }


def main() -> None:
    """Schedule unit jobs by profit into the latest free slot, then an invalid deadline.

    Run from ``dsa/python``::

        python3 -m algorithms.greedy.jobsequencing.job_sequencing
    """
    print("== Job sequencing with deadlines ==")
    jobs = [("a", 2, 100), ("b", 1, 19), ("c", 2, 27), ("d", 1, 25), ("e", 3, 15)]
    # Highest profit first, each in the LATEST free slot before its deadline,
    # which keeps the early slots open for jobs with tight deadlines.
    print(f"job_sequencing({jobs}) -> {job_sequencing(jobs)}")
    print(f"job_sequencing([]) -> {job_sequencing([])}")
    try:
        job_sequencing([("x", 0, 10)])
    except ValueError as error:
        print(f"job_sequencing([('x', 0, 10)]) -> error: {error}")


if __name__ == "__main__":
    main()
