"""Regression: algorithms/sorting.json for ``selection_sort`` (keys: cases, extra_cases, wide_range_cases).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.sorting.selectionsort import selection_sort
from tests.regression.core_sorting_fixture_support import (
    core_check_sort_case,
    core_check_stability_case,
    core_first,
    core_sorting_params,
)

pytestmark = pytest.mark.regression


@pytest.mark.parametrize("entry", core_sorting_params("selection_sort", ("cases", "extra_cases", "wide_range_cases")))
def test_selection_sort_fixture_cases(entry: tuple[str, dict[str, Any]]) -> None:
    _, case = entry
    core_check_sort_case(selection_sort, case)
