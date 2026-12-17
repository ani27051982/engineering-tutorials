"""Unit tests for :mod:`algorithms.searching.linearsearch`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.searching.linearsearch import linear_search

pytestmark = pytest.mark.unit


def test_linear_search_on_unsorted_data() -> None:
    assert linear_search([4, 2, 9, 2], 2) == 1
    assert linear_search([4, 2, 9], 7) == -1
    assert linear_search([], 1) == -1
