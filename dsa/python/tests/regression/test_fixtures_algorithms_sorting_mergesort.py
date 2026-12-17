"""Regression: algorithms/sorting.json for ``merge_sort`` (keys: extra_cases, wide_range_cases, stability_cases).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.sorting.mergesort import merge_sort
from tests.regression.core_sorting_fixture_support import (
    core_check_sort_case,
    core_check_stability_case,
    core_first,
    core_sorting_params,
)

pytestmark = pytest.mark.regression


@pytest.mark.parametrize("entry", core_sorting_params("merge_sort", ("extra_cases", "wide_range_cases")))
def test_merge_sort_fixture_cases(entry: tuple[str, dict[str, Any]]) -> None:
    _, case = entry
    core_check_sort_case(merge_sort, case)


@pytest.mark.parametrize("entry", core_sorting_params("merge_sort", ("stability_cases",)))
def test_merge_sort_is_stable_on_fixture_records(entry: tuple[str, dict[str, Any]]) -> None:
    _, case = entry
    core_check_stability_case(lambda records: merge_sort(records, key=core_first), case)
