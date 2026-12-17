"""Named regressions for union-find: the exact union-by-rank rule decides the roots.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from datastructures.disjointset import DisjointSet

pytestmark = pytest.mark.regression


def test_union_by_rank_tie_makes_first_root_parent() -> None:
    """On equal ranks the FIRST argument's root becomes the parent."""
    dsu = DisjointSet(4)
    assert dsu.union(1, 0)
    assert dsu.find(0) == 1
    assert dsu.union(3, 2)
    assert dsu.union(3, 1)  # both roots have rank 1: 3 wins
    assert [dsu.find(x) for x in range(4)] == [3, 3, 3, 3]


def test_union_by_rank_increments_rank_only_on_tie() -> None:
    """Attaching a lower-rank root must not grow the winner's rank, so a later tie still goes to argument one."""
    dsu = DisjointSet(5)
    dsu.union(0, 1)  # rank(0) = 1
    dsu.union(2, 0)  # rank 0 < rank 1: 2 goes under 0, rank(0) stays 1
    assert dsu.find(2) == 0
    dsu.union(3, 4)  # rank(3) = 1
    dsu.union(3, 0)  # tie at rank 1: 3 wins. If rank(0) had grown to 2, 0 would win.
    assert dsu.find(0) == 3 and dsu.find(4) == 3


def test_union_same_set_returns_false_and_keeps_count() -> None:
    """Uniting two elements that are already together changes nothing."""
    dsu = DisjointSet(3)
    assert dsu.union(0, 1) is True
    assert dsu.count() == 2
    assert dsu.union(1, 0) is False
    assert dsu.count() == 2 and dsu.size_of(0) == 2
    assert dsu.groups() == [[0, 1], [2]]
