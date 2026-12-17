"""Regression: every case in fixtures/regression/decorator.json.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from structural.decorator import ADDONS, BASES, make_beverage
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

DATA = load_fixture("decorator")


def test_code_menu_matches_fixture_menu() -> None:
    menu = DATA["menu"]
    assert {k: BASES[k]().cost() for k in BASES} == menu["bases"]
    assert set(ADDONS) == set(menu["addons"])
    for key, price in menu["addons"].items():
        # An add-on's price is what it adds on top of any base.
        assert ADDONS[key](BASES["espresso"]()).cost() - 200 == price


@pytest.mark.parametrize("case", DATA["cases"], ids=lambda c: "+".join([c["base"], *c["addons"]]))
def test_decorator_case(case: dict[str, Any]) -> None:
    drink = make_beverage(case["base"], case["addons"])
    assert drink.cost() == case["expected_cost"]
    assert drink.description() == case["expected_description"]
