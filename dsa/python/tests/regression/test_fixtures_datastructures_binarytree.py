"""Regression: replay datastructures/binarytree.json (op scripts ``cases`` and function cases ``from_level_order``).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from datastructures.binarytree import BinaryTree
from tests.support import load_fixture, op_script_cases
from tests.support_datastructures import check_function_case, function_cases, replay_ds_script

pytestmark = pytest.mark.regression

FIXTURE = "datastructures/binarytree.json"


@pytest.mark.parametrize("case", op_script_cases(FIXTURE, key="cases"))
def test_binary_tree_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(BinaryTree(*case["args"]), case["ops"], case["expected"], case["name"])


@pytest.mark.parametrize("case", function_cases(FIXTURE, "from_level_order"))
def test_binary_tree_from_level_order(case: dict[str, Any]) -> None:
    check_function_case(lambda: BinaryTree(case["level_order"]).to_level_order(), case["expected"], str(case))


def test_binary_tree_fixture_has_both_keys() -> None:
    data = load_fixture(FIXTURE)
    assert data["cases"] and data["from_level_order"]
