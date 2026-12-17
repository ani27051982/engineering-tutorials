"""Regression: algorithms/greedy.json (activity selection, fractional knapsack, Huffman, job sequencing).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.greedy.activityselection import activity_selection
from algorithms.greedy.fractionalknapsack import fractional_knapsack
from algorithms.greedy.huffmancoding import huffman_codes, huffman_total_bits
from algorithms.greedy.jobsequencing import job_sequencing
from tests.support import ERROR, assert_same, load_fixture
from tests.support_more import case_id, expect

pytestmark = pytest.mark.regression

GREEDY = load_fixture("algorithms/greedy.json")


def test_every_key_is_replayed() -> None:
    assert set(GREEDY) == {"activity_selection", "fractional_knapsack", "huffman", "job_sequencing"}


@pytest.mark.parametrize("case", GREEDY["activity_selection"], ids=case_id)
def test_activity_selection(case: dict[str, Any]) -> None:
    expect(lambda: activity_selection(case["activities"]), case["expected"], case["name"])


@pytest.mark.parametrize("case", GREEDY["fractional_knapsack"], ids=case_id)
def test_fractional_knapsack(case: dict[str, Any]) -> None:
    args = (case["weights"], case["values"], case["capacity"])
    if case["expected"] == ERROR:
        with pytest.raises(ValueError):
            fractional_knapsack(*args)
        return
    result = fractional_knapsack(*args)
    assert isinstance(result, float), case["name"]
    assert abs(result - case["expected"]) <= 1e-6, f"{case['name']}: got {result}, expected {case['expected']}"


@pytest.mark.parametrize("case", GREEDY["huffman"], ids=case_id)
def test_huffman(case: dict[str, Any]) -> None:
    freqs = case["frequencies"]
    if case["codes"] == ERROR:
        assert case["total_bits"] == ERROR
        with pytest.raises(ValueError):
            huffman_codes(freqs)
        with pytest.raises(ValueError):
            huffman_total_bits(freqs)
        return
    codes = [list(pair) for pair in huffman_codes(freqs)]  # tuples -> JSON-style lists
    assert_same(codes, case["codes"], f"{case['name']} codes")
    assert_same(huffman_total_bits(freqs), case["total_bits"], f"{case['name']} total_bits")


@pytest.mark.parametrize("case", GREEDY["job_sequencing"], ids=case_id)
def test_job_sequencing(case: dict[str, Any]) -> None:
    expect(lambda: job_sequencing(case["jobs"]), case["expected"], case["name"])
