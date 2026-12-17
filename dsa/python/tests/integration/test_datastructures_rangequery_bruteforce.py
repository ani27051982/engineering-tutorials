"""Integration: segment tree and Fenwick tree agree with each other and with brute force on seeded random updates.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from datastructures.rangequery import FenwickTree, SegmentTree

pytestmark = pytest.mark.integration


@pytest.mark.parametrize("seed", range(6))
def test_segment_and_fenwick_agree_with_brute_force(seed: int) -> None:
    rng = random.Random(seed)
    n = rng.randint(1, 64)
    values = [rng.randint(-100, 100) for _ in range(n)]
    segment, fenwick = SegmentTree(values), FenwickTree(values)
    for _ in range(300):
        i, value = rng.randrange(n), rng.randint(-100, 100)
        if rng.random() < 0.5:
            segment.update(i, value)
            fenwick.update(i, value)
            values[i] = value
        else:  # the segment tree only assigns, so express the add as an assignment
            fenwick.add(i, value)
            values[i] += value
            segment.update(i, values[i])
        left = rng.randrange(n)
        right = rng.randrange(left, n)
        brute = sum(values[left : right + 1])
        assert segment.range_sum(left, right) == fenwick.range_sum(left, right) == brute
        assert segment.range_min(left, right) == min(values[left : right + 1])
        assert fenwick.prefix_sum(right) == sum(values[: right + 1])
    assert segment.to_list() == fenwick.to_list() == values
