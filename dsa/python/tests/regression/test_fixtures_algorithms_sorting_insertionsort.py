"""Regression: algorithms/sorting.json for ``insertion_sort`` (keys: extra_cases, wide_range_cases, stability_cases).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.sorting.insertionsort import insertion_sort
from tests.regression.core_sorting_fixture_support import (
    core_check_sort_case,
    core_check_stability_case,
    core_first,
    core_sorting_params,
)

pytestmark = pytest.mark.regression


@pytest.mark.parametrize("entry", core_sorting_params("insertion_sort", ("extra_cases", "wide_range_cases")))
def test_insertion_sort_fixture_cases(entry: tuple[str, dict[str, Any]]) -> None:
    _, case = entry
    core_check_sort_case(insertion_sort, case)


@pytest.mark.parametrize("entry", core_sorting_params("insertion_sort", ("stability_cases",)))
def test_insertion_sort_is_stable_on_fixture_records(entry: tuple[str, dict[str, Any]]) -> None:
    _, case = entry
    core_check_stability_case(lambda records: insertion_sort(records, key=core_first), case)
