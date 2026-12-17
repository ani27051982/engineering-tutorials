"""Regression: replay datastructures/heap.json (keys ``minheap``, ``maxheap``, ``priorityqueue``).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from datastructures.heap import MaxHeap, MinHeap, PriorityQueue
from tests.support import load_fixture, op_script_cases
from tests.support_datastructures import replay_ds_script

pytestmark = pytest.mark.regression

FIXTURE = "datastructures/heap.json"


@pytest.mark.parametrize("case", op_script_cases(FIXTURE, key="minheap"))
def test_min_heap_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(MinHeap[int](), case["ops"], case["expected"], case["name"])


@pytest.mark.parametrize("case", op_script_cases(FIXTURE, key="maxheap"))
def test_max_heap_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(MaxHeap[int](), case["ops"], case["expected"], case["name"])


@pytest.mark.parametrize("case", op_script_cases(FIXTURE, key="priorityqueue"))
def test_priority_queue_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(PriorityQueue[str](), case["ops"], case["expected"], case["name"])


def test_heap_fixture_has_all_keys() -> None:
    data = load_fixture(FIXTURE)
    assert data["minheap"] and data["maxheap"] and data["priorityqueue"]
