"""Named regressions: binary search on the answer (overflow, search range, integer ceil).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.searching.binarysearchonanswer import integer_sqrt, min_eating_speed, ship_within_days
from tests.regression.core_named_case import core_named_case
from tests.support import load_fixture

pytestmark = pytest.mark.regression


def core_named_cases_integer_sqrt() -> list[dict[str, int]]:
    """The ``integer_sqrt`` cases (they have no names, only ``n``)."""
    cases: list[dict[str, int]] = load_fixture("algorithms/searching.json")["integer_sqrt"]
    return cases


def test_integer_sqrt_mid_squared_overflows() -> None:
    """``mid * mid`` overflows 64 bits near 2^53 in fixed-width languages (``hi`` starts at ``n + 1``).

    Python ints cannot overflow, so here this pins the exact answers at the top
    of the supported range (the lesson compares ``mid <= n // mid`` anyway).
    """
    case = next(c for c in core_named_cases_integer_sqrt() if c["n"] == 2**53 - 1)
    assert integer_sqrt(case["n"]) == case["expected"] == 94906265
    for root in (94906265, 94906266, 3037000499):
        assert integer_sqrt(root * root) == root
        assert integer_sqrt(root * root - 1) == root - 1


def test_ship_capacity_lower_bound_below_heaviest_package() -> None:
    """Starting the search at 1 lets the greedy count 'fit' a package heavier than the ship."""
    for name in ("single package", "one per day"):
        case = core_named_case("searching", "ship_within_days", name)
        assert ship_within_days(case["weights"], case["days"]) == case["expected"], name


def test_koko_hours_float_ceil() -> None:
    """``math.ceil(p / k)`` rounds through a float and is wrong for huge piles."""
    case = core_named_case("searching", "min_eating_speed", "huge pile")
    assert min_eating_speed(case["piles"], case["h"]) == case["expected"]
