"""Regression: algorithms/searching.json ``integer_sqrt``, ``ship_within_days`` and ``min_eating_speed``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from algorithms.searching.binarysearchonanswer import integer_sqrt, min_eating_speed, ship_within_days
from tests.regression.core_searching_fixture_support import core_cases
from tests.support import ERROR, assert_same

pytestmark = pytest.mark.regression


@pytest.mark.parametrize("case", core_cases("integer_sqrt"))
def test_integer_sqrt_fixture_cases(case: dict[str, Any]) -> None:
    if case["expected"] == ERROR:
        with pytest.raises(ValueError):
            integer_sqrt(case["n"])
    else:
        assert_same(integer_sqrt(case["n"]), case["expected"], f"n={case['n']}")


@pytest.mark.parametrize("case", core_cases("ship_within_days"))
def test_ship_within_days_fixture_cases(case: dict[str, Any]) -> None:
    if case["expected"] == ERROR:
        with pytest.raises(ValueError):
            ship_within_days(case["weights"], case["days"])
    else:
        assert_same(ship_within_days(case["weights"], case["days"]), case["expected"], case["name"])


@pytest.mark.parametrize("case", core_cases("min_eating_speed"))
def test_min_eating_speed_fixture_cases(case: dict[str, Any]) -> None:
    if case["expected"] == ERROR:
        with pytest.raises(ValueError):
            min_eating_speed(case["piles"], case["h"])
    else:
        assert_same(min_eating_speed(case["piles"], case["h"]), case["expected"], case["name"])
