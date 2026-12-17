"""Regression: replay datastructures/array.json (the dynamic array) on a fresh ``DynamicArray`` per case.

The same JSON is replayed by all six languages, so any drift from the Python
reference in ``tools/generate_fixtures.py`` shows up here.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from datastructures.array import DynamicArray
from tests.support import load_fixture, op_script_cases, run_op_script

pytestmark = pytest.mark.regression

FIXTURE = "datastructures/array.json"


@pytest.mark.parametrize("case", op_script_cases(FIXTURE))
def test_operation_script(case: dict[str, Any]) -> None:
    run_op_script(DynamicArray(), case["ops"], case["expected"], case["name"])


def test_fixture_file_has_cases() -> None:
    assert load_fixture(FIXTURE)["cases"], f"{FIXTURE} has no cases"
