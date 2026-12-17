"""Regression: replay datastructures/disjointset.json; the scripts compare exact roots (union-by-rank tie rule).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from datastructures.disjointset import DisjointSet
from tests.support import load_fixture, op_script_cases
from tests.support_datastructures import replay_ds_script

pytestmark = pytest.mark.regression

FIXTURE = "datastructures/disjointset.json"


@pytest.mark.parametrize("case", op_script_cases(FIXTURE))
def test_disjoint_set_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(DisjointSet(*case["args"]), case["ops"], case["expected"], case["name"])


def test_disjoint_set_fixture_has_cases() -> None:
    assert load_fixture(FIXTURE)["cases"]
