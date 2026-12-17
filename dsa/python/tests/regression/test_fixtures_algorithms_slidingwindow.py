"""Regression: algorithms/slidingwindow.json (fixed window sum, longest distinct substring, minimum window).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.slidingwindow.longestsubstringwithoutrepeats import longest_substring_without_repeats
from algorithms.slidingwindow.maxsumsubarray import max_sum_subarray
from algorithms.slidingwindow.minimumwindowsubstring import minimum_window_substring
from tests.support import assert_same, load_fixture
from tests.support_more import case_id, expect

pytestmark = pytest.mark.regression

SW = load_fixture("algorithms/slidingwindow.json")


def test_every_key_is_replayed() -> None:
    assert set(SW) == {"max_sum_subarray", "longest_substring_without_repeats", "minimum_window_substring"}


@pytest.mark.parametrize("case", SW["max_sum_subarray"], ids=case_id)
def test_max_sum_subarray(case: dict[str, Any]) -> None:
    expect(lambda: max_sum_subarray(case["array"], case["k"]), case["expected"], case["name"])


@pytest.mark.parametrize("case", SW["longest_substring_without_repeats"], ids=case_id)
def test_longest_substring_without_repeats(case: dict[str, Any]) -> None:
    result = longest_substring_without_repeats(case["text"])
    assert_same(result, case["substring"], f"{case['text']!r} substring")
    assert_same(len(result), case["length"], f"{case['text']!r} length")


@pytest.mark.parametrize("case", SW["minimum_window_substring"], ids=case_id)
def test_minimum_window_substring(case: dict[str, Any]) -> None:
    assert_same(minimum_window_substring(case["s"], case["t"]), case["expected"], f"{case['s']!r}/{case['t']!r}")
