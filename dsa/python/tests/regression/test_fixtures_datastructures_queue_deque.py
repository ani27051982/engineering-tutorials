"""Regression: replay datastructures/queue.json key ``deque`` on a fresh ``Deque`` per case.

The FIFO queue's ``cases`` key is replayed by ``test_fixtures_datastructures_queue.py``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from datastructures.queue.deque import Deque
from tests.support import load_fixture, op_script_cases
from tests.support_datastructures import replay_ds_script

pytestmark = pytest.mark.regression

FIXTURE = "datastructures/queue.json"


@pytest.mark.parametrize("case", op_script_cases(FIXTURE, key="deque"))
def test_deque_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(Deque(), case["ops"], case["expected"], case["name"])


def test_deque_fixture_has_cases() -> None:
    assert load_fixture(FIXTURE)["deque"], f"{FIXTURE} has no deque cases"
