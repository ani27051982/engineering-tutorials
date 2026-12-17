"""Unit tests for the Flyweight pattern (structural/flyweight).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import dataclasses

import pytest

from structural.flyweight import Forest, MemoryEstimate, TreeFactory, TreeType

pytestmark = pytest.mark.unit


def test_factory_returns_the_same_object_for_the_same_fields() -> None:
    factory = TreeFactory()
    first = factory.get_tree_type("Oak", "green", "rough")
    assert factory.get_tree_type("Oak", "green", "rough") is first
    assert factory.get_tree_type("Oak", "green", "smooth") is not first
    assert factory.type_count() == 2


def test_tree_type_is_immutable() -> None:
    oak = TreeType("Oak", "green", "rough")
    with pytest.raises(dataclasses.FrozenInstanceError):
        oak.color = "red"  # type: ignore[misc]


def test_trees_keep_only_position_and_a_reference() -> None:
    forest = Forest()
    a = forest.plant_tree(1, 2, "Oak", "green", "rough")
    b = forest.plant_tree(-3, 0, "Oak", "green", "rough")
    assert a.type is b.type
    assert {f.name for f in dataclasses.fields(a)} == {"x", "y", "type"}
    assert forest.draw() == ["Oak [green, rough] at (1, 2)", "Oak [green, rough] at (-3, 0)"]


@pytest.mark.parametrize("fields", [("", "green", "rough"), ("Oak", " ", "rough"), ("Oak", "green", "")])
def test_blank_fields_are_rejected_before_caching(fields: tuple[str, str, str]) -> None:
    forest = Forest()
    with pytest.raises(ValueError):
        forest.plant_tree(0, 0, *fields)
    assert (forest.tree_count(), forest.type_count()) == (0, 0)


def test_memory_estimate_model() -> None:
    forest = Forest()
    assert forest.memory_estimate() == MemoryEstimate(0, 0)
    for i in range(5):
        forest.plant_tree(i, i, "Oak", "green", "rough")  # intrinsic 3 + 5 + 5 = 13 bytes
    estimate = forest.memory_estimate()
    assert estimate.with_flyweight == 5 * 24 + 13
    assert estimate.without_flyweight == 5 * (16 + 13)
    assert estimate.saved == 12


def test_forests_can_share_one_factory() -> None:
    factory = TreeFactory()
    north, south = Forest(factory), Forest(factory)
    north.plant_tree(0, 0, "Pine", "green", "needles")
    south.plant_tree(5, 5, "Pine", "green", "needles")
    assert north.factory is south.factory
    assert factory.type_count() == 1
    assert north.type_count() == south.type_count() == 1
