"""Regression: algorithms/bitmanipulation.json (popcount, power of two, single number, bitmask subsets).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.bitmanipulation.bitmasksubsets import bitmask_subsets
from algorithms.bitmanipulation.countsetbits import count_set_bits
from algorithms.bitmanipulation.poweroftwo import is_power_of_two
from algorithms.bitmanipulation.singlenumber import single_number
from tests.support import load_fixture
from tests.support_more import case_id, expect

pytestmark = pytest.mark.regression

BITS = load_fixture("algorithms/bitmanipulation.json")


def test_every_key_is_replayed() -> None:
    assert set(BITS) == {"count_set_bits", "is_power_of_two", "single_number", "bitmask_subsets"}


@pytest.mark.parametrize("case", BITS["count_set_bits"], ids=case_id)
def test_count_set_bits(case: dict[str, Any]) -> None:
    expect(lambda: count_set_bits(case["n"]), case["expected"], f"n={case['n']}")


@pytest.mark.parametrize("case", BITS["is_power_of_two"], ids=case_id)
def test_is_power_of_two(case: dict[str, Any]) -> None:
    expect(lambda: is_power_of_two(case["n"]), case["expected"], f"n={case['n']}")


@pytest.mark.parametrize("case", BITS["single_number"], ids=case_id)
def test_single_number(case: dict[str, Any]) -> None:
    expect(lambda: single_number(case["array"]), case["expected"], repr(case["array"]))


@pytest.mark.parametrize("case", BITS["bitmask_subsets"], ids=case_id)
def test_bitmask_subsets(case: dict[str, Any]) -> None:
    expect(lambda: bitmask_subsets(case["items"]), case["expected"], f"{len(case['items'])} items")
