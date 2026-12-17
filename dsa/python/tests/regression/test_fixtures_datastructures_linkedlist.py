"""Regression: replay datastructures/linkedlist.json (the singly linked list) on a fresh ``LinkedList`` per case.

The same JSON is replayed by all six languages, so any drift from the Python
reference in ``tools/generate_fixtures.py`` shows up here.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from datastructures.linkedlist import LinkedList
from tests.support import load_fixture, op_script_cases, run_op_script

pytestmark = pytest.mark.regression

FIXTURE = "datastructures/linkedlist.json"


@pytest.mark.parametrize("case", op_script_cases(FIXTURE))
def test_operation_script(case: dict[str, Any]) -> None:
    run_op_script(LinkedList(), case["ops"], case["expected"], case["name"])


def test_fixture_file_has_cases() -> None:
    assert load_fixture(FIXTURE)["cases"], f"{FIXTURE} has no cases"
