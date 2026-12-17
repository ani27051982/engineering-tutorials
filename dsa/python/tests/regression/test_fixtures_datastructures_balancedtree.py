"""Regression: replay datastructures/balancedtree.json (keys ``avl`` and ``redblack``).

Both trees' shapes are deterministic, so the fixtures compare exact preorders
(and colours for the red-black tree).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from datastructures.balancedtree import AVLTree, RedBlackTree
from tests.support import load_fixture, op_script_cases
from tests.support_datastructures import replay_ds_script

pytestmark = pytest.mark.regression

FIXTURE = "datastructures/balancedtree.json"


@pytest.mark.parametrize("case", op_script_cases(FIXTURE, key="avl"))
def test_avl_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(AVLTree[int](), case["ops"], case["expected"], case["name"])


@pytest.mark.parametrize("case", op_script_cases(FIXTURE, key="redblack"))
def test_red_black_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(RedBlackTree[int](), case["ops"], case["expected"], case["name"])


def test_balanced_tree_fixture_has_both_keys() -> None:
    data = load_fixture(FIXTURE)
    assert data["avl"] and data["redblack"]
