"""Regression: algorithms/dynamicprogramming.json (fibonacci, coin change, LCS, knapsack).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.dynamicprogramming.coinchange import coin_change
from algorithms.dynamicprogramming.fibonacci import fibonacci, fibonacci_memo
from algorithms.dynamicprogramming.knapsack import knapsack
from algorithms.dynamicprogramming.longestcommonsubsequence import lcs
from tests.support import assert_same, load_fixture

pytestmark = pytest.mark.regression

DP = load_fixture("algorithms/dynamicprogramming.json")


@pytest.mark.parametrize("case", DP["fibonacci"], ids=lambda c: f"n={c['n']}")
def test_fibonacci(case: dict[str, Any]) -> None:
    assert_same(fibonacci(case["n"]), case["expected"], "bottom-up")
    assert_same(fibonacci_memo(case["n"]), case["expected"], "memoised")


@pytest.mark.parametrize("case", DP["coin_change"], ids=lambda c: f"{c['coins']}->{c['amount']}")
def test_coin_change(case: dict[str, Any]) -> None:
    assert_same(coin_change(case["coins"], case["amount"]), case["expected"], "coin_change")


@pytest.mark.parametrize("case", DP["lcs"], ids=lambda c: f"{c['a']!r},{c['b']!r}")
def test_lcs(case: dict[str, Any]) -> None:
    assert_same(lcs(case["a"], case["b"]), case["expected"], "lcs")


@pytest.mark.parametrize("case", DP["knapsack"], ids=lambda c: f"cap={c['capacity']},n={len(c['weights'])}")
def test_knapsack(case: dict[str, Any]) -> None:
    assert_same(knapsack(case["weights"], case["values"], case["capacity"]), case["expected"], "knapsack")
