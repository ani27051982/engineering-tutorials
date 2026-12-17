"""Unit tests for the Decorator pattern (structural/decorator).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from structural.decorator import Espresso, HouseBlend, Milk, Sugar, Whip, make_beverage

pytestmark = pytest.mark.unit


def test_base_drinks() -> None:
    assert (Espresso().cost(), Espresso().description()) == (200, "Espresso")
    assert (HouseBlend().cost(), HouseBlend().description()) == (150, "House Blend")


def test_single_addon_adds_price_and_name() -> None:
    drink = Milk(Espresso())
    assert drink.cost() == 250
    assert drink.description() == "Espresso, Milk"


def test_decorators_stack_in_wrapping_order() -> None:
    drink = Whip(Sugar(Milk(HouseBlend())))
    assert drink.cost() == 150 + 50 + 20 + 70
    assert drink.description() == "House Blend, Milk, Sugar, Whip"


def test_same_addon_can_be_applied_twice() -> None:
    assert Whip(Whip(Espresso())).cost() == 340


def test_decorating_does_not_change_the_wrapped_object() -> None:
    base = Espresso()
    Milk(base)
    assert base.cost() == 200


def test_make_beverage_from_menu_keys() -> None:
    drink = make_beverage("house_blend", ["sugar", "milk"])
    assert (drink.cost(), drink.description()) == (220, "House Blend, Sugar, Milk")


@pytest.mark.parametrize(("base", "addons"), [("latte", []), ("espresso", ["caramel"])])
def test_make_beverage_rejects_unknown_items(base: str, addons: list[str]) -> None:
    with pytest.raises(KeyError):
        make_beverage(base, addons)
