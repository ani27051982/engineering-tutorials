"""Unit tests for :mod:`algorithms.twopointers.removeduplicates`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.twopointers.removeduplicates import remove_duplicates

pytestmark = pytest.mark.unit


def test_remove_duplicates_returns_new_list() -> None:
    values = [0, 0, 1, 1, 1, 2, 3, 3]
    assert remove_duplicates(values) == [0, 1, 2, 3]
    assert values == [0, 0, 1, 1, 1, 2, 3, 3]
    assert remove_duplicates([]) == []
