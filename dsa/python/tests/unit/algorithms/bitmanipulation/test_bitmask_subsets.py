"""Unit tests for :mod:`algorithms.bitmanipulation.bitmasksubsets`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.bitmanipulation.bitmasksubsets import MAX_ITEMS, bitmask_subsets

pytestmark = pytest.mark.unit


def test_mask_order() -> None:
    assert bitmask_subsets([1, 2, 3]) == [[], [1], [2], [1, 2], [3], [1, 3], [2, 3], [1, 2, 3]]
    assert bitmask_subsets([]) == [[]]
    assert bitmask_subsets([5, 5]) == [[], [5], [5], [5, 5]]


@pytest.mark.parametrize("n", range(10))
def test_count_and_full_set(n: int) -> None:
    items = list(range(n))
    result = bitmask_subsets(items)
    assert len(result) == 2**n
    assert result[-1] == items


def test_largest_allowed_size_and_error_above_it() -> None:
    assert MAX_ITEMS == 20
    with pytest.raises(ValueError):
        bitmask_subsets(list(range(MAX_ITEMS + 1)))
