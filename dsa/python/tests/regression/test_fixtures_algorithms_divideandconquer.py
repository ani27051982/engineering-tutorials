"""Regression: algorithms/divideandconquer.json (inversions, quickselect, closest pair, Strassen).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.divideandconquer.closestpair import closest_pair
from algorithms.divideandconquer.mergesort import merge_sort_count_inversions
from algorithms.divideandconquer.quickselect import quickselect
from algorithms.divideandconquer.strassen import strassen
from tests.support import assert_same, load_fixture
from tests.support_more import case_id, expect

pytestmark = pytest.mark.regression

DC = load_fixture("algorithms/divideandconquer.json")


def test_every_key_is_replayed() -> None:
    assert set(DC) == {"inversions", "quickselect", "closest_pair", "strassen"}


@pytest.mark.parametrize("case", DC["inversions"], ids=case_id)
def test_inversions(case: dict[str, Any]) -> None:
    result = merge_sort_count_inversions(case["array"])
    assert_same(result["sorted"], case["sorted"], f"{case['name']} sorted")
    assert_same(result["inversions"], case["inversions"], f"{case['name']} inversions")


@pytest.mark.parametrize("case", DC["quickselect"], ids=case_id)
def test_quickselect(case: dict[str, Any]) -> None:
    expect(lambda: quickselect(case["array"], case["k"]), case["expected"], case["name"])


@pytest.mark.parametrize("case", DC["closest_pair"], ids=case_id)
def test_closest_pair(case: dict[str, Any]) -> None:
    expect(lambda: closest_pair(case["points"]), case["expected"], case["name"])


@pytest.mark.parametrize("case", DC["strassen"], ids=case_id)
def test_strassen(case: dict[str, Any]) -> None:
    expect(lambda: strassen(case["a"], case["b"]), case["expected"], case["name"])
