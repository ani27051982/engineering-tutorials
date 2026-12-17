"""Regression: replay datastructures/linkedlist.json key ``doubly`` on a fresh ``DoublyLinkedList`` per case.

The singly linked list's ``cases`` key is replayed by
``test_fixtures_datastructures_linkedlist.py``; this file covers only the new
doubly linked variant.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from datastructures.linkedlist.doubly_linked_list import DoublyLinkedList
from tests.support import load_fixture, op_script_cases
from tests.support_datastructures import replay_ds_script

pytestmark = pytest.mark.regression

FIXTURE = "datastructures/linkedlist.json"


@pytest.mark.parametrize("case", op_script_cases(FIXTURE, key="doubly"))
def test_doubly_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(DoublyLinkedList(), case["ops"], case["expected"], case["name"])


def test_doubly_fixture_has_cases() -> None:
    assert load_fixture(FIXTURE)["doubly"], f"{FIXTURE} has no doubly cases"
