"""Named regressions for the segment tree and the Fenwick tree.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.rangequery import FenwickTree, SegmentTree

pytestmark = pytest.mark.regression


def test_segment_tree_update_is_assignment_not_increment() -> None:
    """``update(i, v)`` sets ``a[i] = v``; updating the same index twice exposes ``+=``."""
    tree = SegmentTree([1, 2, 3])
    tree.update(1, 10)
    tree.update(1, 10)
    assert tree.get(1) == 10
    assert tree.range_sum(0, 2) == 14
    assert tree.range_min(1, 2) == 3


def test_fenwick_prefix_sum_is_inclusive() -> None:
    """``prefix_sum(i)`` includes ``a[i]``; an exclusive version is off by one element."""
    tree = FenwickTree([5, 1, 4])
    assert [tree.prefix_sum(i) for i in range(3)] == [5, 6, 10]
    assert tree.range_sum(0, 0) == 5 and tree.range_sum(2, 2) == 4


def test_fenwick_update_delta_needs_64_bits() -> None:
    """``value - a[i]`` in 32 bits wraps from -2e9 to 2e9 and breaks every later sum."""
    tree = FenwickTree([-2_000_000_000, 1])
    tree.update(0, 2_000_000_000)
    assert tree.prefix_sum(0) == 2_000_000_000
    assert tree.range_sum(0, 1) == 2_000_000_001


@pytest.mark.parametrize("n", [7, 11])
def test_range_query_non_power_of_two_length(n: int) -> None:
    """Lengths that are not powers of two need the 4n bound and careful 1-based indexing."""
    values = [(i * 7) % 5 - 2 for i in range(n)]
    seg, fen = SegmentTree(values), FenwickTree(values)
    for left in range(n):
        for right in range(left, n):
            expected = sum(values[left : right + 1])
            assert seg.range_sum(left, right) == expected
            assert fen.range_sum(left, right) == expected
            assert seg.range_min(left, right) == min(values[left : right + 1])
