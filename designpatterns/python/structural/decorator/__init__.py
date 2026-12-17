"""Decorator pattern: coffee add-ons that wrap a ``Beverage`` and change its price.

Author: Animesh Kumar Dubey
"""

from structural.decorator.coffee import (
    ADDONS,
    BASES,
    AddOn,
    Beverage,
    Espresso,
    HouseBlend,
    Milk,
    Sugar,
    Whip,
    make_beverage,
)

__all__ = [
    "ADDONS",
    "BASES",
    "AddOn",
    "Beverage",
    "Espresso",
    "HouseBlend",
    "Milk",
    "Sugar",
    "Whip",
    "make_beverage",
]
