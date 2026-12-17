"""Regression: replay datastructures/hashtable.json (keys ``chaining`` and ``linearprobing``).

Both keys hold the same scripts; with the shared resize policy the two tables
must also report the same capacities.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from datastructures.hashtable import ChainingHashTable, LinearProbingHashTable
from tests.support import load_fixture, op_script_cases
from tests.support_datastructures import replay_ds_script

pytestmark = pytest.mark.regression

FIXTURE = "datastructures/hashtable.json"


@pytest.mark.parametrize("case", op_script_cases(FIXTURE, key="chaining"))
def test_chaining_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(ChainingHashTable(), case["ops"], case["expected"], case["name"])


@pytest.mark.parametrize("case", op_script_cases(FIXTURE, key="linearprobing"))
def test_linear_probing_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(LinearProbingHashTable(), case["ops"], case["expected"], case["name"])


def test_hashtable_fixture_keys_hold_the_same_scripts() -> None:
    data = load_fixture(FIXTURE)
    assert data["chaining"] and data["chaining"] == data["linearprobing"]
