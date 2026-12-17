"""Regression: replay datastructures/rangequery.json (keys ``segmenttree`` and ``fenwicktree``).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from datastructures.rangequery import FenwickTree, SegmentTree
from tests.support import load_fixture, op_script_cases
from tests.support_datastructures import replay_ds_script

pytestmark = pytest.mark.regression

FIXTURE = "datastructures/rangequery.json"


@pytest.mark.parametrize("case", op_script_cases(FIXTURE, key="segmenttree"))
def test_segment_tree_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(SegmentTree(*case["args"]), case["ops"], case["expected"], case["name"])


@pytest.mark.parametrize("case", op_script_cases(FIXTURE, key="fenwicktree"))
def test_fenwick_tree_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(FenwickTree(*case["args"]), case["ops"], case["expected"], case["name"])


def test_range_query_fixture_has_both_keys() -> None:
    data = load_fixture(FIXTURE)
    assert data["segmenttree"] and data["fenwicktree"]
