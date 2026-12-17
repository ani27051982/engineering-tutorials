"""Regression: algorithms/sorting.json for ``counting_sort`` (keys: extra_cases, stability_cases).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.sorting.countingsort import counting_sort
from tests.regression.core_sorting_fixture_support import (
    core_check_sort_case,
    core_check_stability_case,
    core_first,
    core_sorting_params,
)

pytestmark = pytest.mark.regression


@pytest.mark.parametrize("entry", core_sorting_params("counting_sort", ("extra_cases",)))
def test_counting_sort_fixture_cases(entry: tuple[str, dict[str, Any]]) -> None:
    _, case = entry
    core_check_sort_case(counting_sort, case)


@pytest.mark.parametrize("entry", core_sorting_params("counting_sort", ("stability_cases",)))
def test_counting_sort_is_stable_on_fixture_records(entry: tuple[str, dict[str, Any]]) -> None:
    _, case = entry
    core_check_stability_case(lambda records: counting_sort(records, key=core_first), case)
