"""Regression: replay datastructures/linkedlist.json key ``circular`` on a fresh ``CircularLinkedList`` per case.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from datastructures.linkedlist.circular_linked_list import CircularLinkedList
from tests.support import load_fixture, op_script_cases
from tests.support_datastructures import replay_ds_script

pytestmark = pytest.mark.regression

FIXTURE = "datastructures/linkedlist.json"


@pytest.mark.parametrize("case", op_script_cases(FIXTURE, key="circular"))
def test_circular_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(CircularLinkedList(), case["ops"], case["expected"], case["name"])


def test_circular_fixture_has_cases() -> None:
    assert load_fixture(FIXTURE)["circular"], f"{FIXTURE} has no circular cases"
