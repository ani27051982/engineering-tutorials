"""Decorator: add toppings to a coffee at run time without subclass explosion.

Instead of classes like ``EspressoWithMilkAndWhip``, each add-on *wraps* a
beverage and adds its own price and name. Wrappers can be stacked in any order
and any number of times (double whip is two ``Whip`` wrappers).

Prices are integer cents and match ``fixtures/regression/decorator.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from abc import ABC, abstractmethod
from collections.abc import Callable


class Beverage(ABC):
    """Component interface shared by base drinks and add-on decorators."""

    @abstractmethod
    def cost(self) -> int:
        """Return the price in cents."""

    @abstractmethod
    def description(self) -> str:
        """Return a human-readable name, e.g. ``"Espresso, Milk"``."""


class Espresso(Beverage):
    """Base drink: Espresso, 200 cents."""

    def cost(self) -> int:
        return 200

    def description(self) -> str:
        return "Espresso"


class HouseBlend(Beverage):
    """Base drink: House Blend, 150 cents."""

    def cost(self) -> int:
        return 150

    def description(self) -> str:
        return "House Blend"


class AddOn(Beverage):
    """Base decorator: wraps another beverage and adds ``PRICE`` and ``NAME``.

    Subclasses only declare two constants; the wrapping logic lives here once.
    """

    PRICE: int = 0
    NAME: str = ""

    def __init__(self, inner: Beverage) -> None:
        """Wrap ``inner`` (a base drink or another add-on)."""
        self._inner = inner

    def cost(self) -> int:
        # Delegate first, then add: the total is built from the inside out.
        return self._inner.cost() + self.PRICE

    def description(self) -> str:
        return f"{self._inner.description()}, {self.NAME}"


class Milk(AddOn):
    """Add-on: Milk, +50 cents."""

    PRICE = 50
    NAME = "Milk"


class Sugar(AddOn):
    """Add-on: Sugar, +20 cents."""

    PRICE = 20
    NAME = "Sugar"


class Whip(AddOn):
    """Add-on: Whip, +70 cents."""

    PRICE = 70
    NAME = "Whip"


#: Menu keys (as used in the fixture file) to base drink classes.
BASES: dict[str, Callable[[], Beverage]] = {"espresso": Espresso, "house_blend": HouseBlend}
#: Menu keys to add-on decorator classes.
ADDONS: dict[str, Callable[[Beverage], Beverage]] = {"milk": Milk, "sugar": Sugar, "whip": Whip}


def make_beverage(base: str, addons: list[str]) -> Beverage:
    """Build a drink from menu keys, wrapping add-ons in the order given.

    Raises:
        KeyError: if ``base`` or any add-on is not on the menu.
    """
    if base not in BASES:
        raise KeyError(f"unknown base drink {base!r}")
    drink = BASES[base]()
    for name in addons:
        if name not in ADDONS:
            raise KeyError(f"unknown add-on {name!r}")
        drink = ADDONS[name](drink)
    return drink
