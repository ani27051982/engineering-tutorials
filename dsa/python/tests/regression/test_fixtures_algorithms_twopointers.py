"""Regression: algorithms/twopointers.json (pair sum, remove duplicates, palindrome, container).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.twopointers.containerwithmostwater import max_area
from algorithms.twopointers.pairsum import pair_sum
from algorithms.twopointers.removeduplicates import remove_duplicates
from algorithms.twopointers.validpalindrome import is_palindrome
from tests.support import assert_same, load_fixture

pytestmark = pytest.mark.regression

TWO = load_fixture("algorithms/twopointers.json")


@pytest.mark.parametrize("case", TWO["pair_sum"], ids=lambda c: f"{c['array']}->{c['target']}")
def test_pair_sum(case: dict[str, Any]) -> None:
    assert_same(pair_sum(case["array"], case["target"]), case["expected"], "pair_sum")


@pytest.mark.parametrize("case", TWO["remove_duplicates"], ids=lambda c: repr(c["array"]))
def test_remove_duplicates(case: dict[str, Any]) -> None:
    assert_same(remove_duplicates(case["array"]), case["expected"], "remove_duplicates")


@pytest.mark.parametrize("case", TWO["is_palindrome"], ids=lambda c: repr(c["text"]))
def test_is_palindrome(case: dict[str, Any]) -> None:
    assert_same(is_palindrome(case["text"]), case["expected"], "is_palindrome")


@pytest.mark.parametrize("case", TWO["max_area"], ids=lambda c: repr(c["heights"]))
def test_max_area(case: dict[str, Any]) -> None:
    assert_same(max_area(case["heights"]), case["expected"], "max_area")
