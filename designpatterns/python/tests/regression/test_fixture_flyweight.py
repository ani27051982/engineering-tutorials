"""Regression: every case in fixtures/regression/flyweight.json, plus named bugs.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from structural.flyweight import COORDINATE_BYTES, REFERENCE_BYTES, Forest
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

FIXTURE = load_fixture("flyweight")


def run(ops: list[list[Any]]) -> list[Any]:
    """Replay a script on one fresh forest."""
    forest = Forest()
    out: list[Any] = []
    for kind, *args in ops:
        if kind == "plant":
            try:
                forest.plant_tree(*args)
                out.append(None)
            except ValueError:
                out.append("error")
        elif kind == "tree_count":
            out.append(forest.tree_count())
        elif kind == "type_count":
            out.append(forest.type_count())
        elif kind == "draw":
            out.append(forest.draw())
        elif kind == "memory":
            m = forest.memory_estimate()
            out.append([m.with_flyweight, m.without_flyweight, m.saved])
        else:
            raise AssertionError(f"unknown op {kind!r}")
    return out


def test_cost_model_constants_match_the_fixture() -> None:
    assert (COORDINATE_BYTES, REFERENCE_BYTES) == (FIXTURE["coordinate_bytes"], FIXTURE["reference_bytes"])


@pytest.mark.parametrize("case", FIXTURE["cases"], ids=lambda c: c["name"])
def test_flyweight_case(case: dict[str, Any]) -> None:
    assert run(case["ops"]) == case["expected"]


def test_cache_key_must_not_concatenate_fields() -> None:
    """Bug: keying the cache by ``name + color + texture`` merged ("ab","c","d") with ("a","bc","d")."""
    forest = Forest()
    forest.plant_tree(0, 0, "ab", "c", "d")
    forest.plant_tree(0, 0, "a", "bc", "d")
    assert forest.type_count() == 2
    assert forest.draw()[1] == "a [bc, d] at (0, 0)"


def test_rejected_plant_must_not_leave_a_type_in_the_cache() -> None:
    """Bug: creating the TreeType before validating left a half-made type behind."""
    forest = Forest()
    with pytest.raises(ValueError):
        forest.plant_tree(0, 0, "Oak", "green", " ")
    assert forest.type_count() == 0
