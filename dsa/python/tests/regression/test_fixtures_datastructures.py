"""Regression: replay the shared data-structure operation scripts in ../fixtures/regression.

Each fixture case is ``{"name", "ops", "expected"}`` applied to ONE fresh object.
The same JSON is replayed by all six languages, so any drift from the Python
reference in ``tools/generate_fixtures.py`` shows up here.
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

import pytest

from datastructures.array import DynamicArray
from datastructures.binarysearchtree import BinarySearchTree
from datastructures.linkedlist import LinkedList
from datastructures.queue import Queue
from datastructures.stack import Stack
from tests.support import load_fixture, run_op_script

pytestmark = pytest.mark.regression

#: fixture file name -> factory producing a fresh object for each case
FACTORIES: dict[str, Callable[[], object]] = {
    "array": DynamicArray,
    "linkedlist": LinkedList,
    "stack": Stack,
    "queue": Queue,
    "binarysearchtree": BinarySearchTree,
}


def _all_cases() -> list[Any]:
    params = []
    for fixture, factory in FACTORIES.items():
        for case in load_fixture(fixture)["cases"]:
            params.append(pytest.param(factory, case, id=f"{fixture}: {case['name']}"))
    return params


@pytest.mark.parametrize(("factory", "case"), _all_cases())
def test_operation_script(factory: Callable[[], object], case: dict[str, Any]) -> None:
    run_op_script(factory(), case["ops"], case["expected"], case["name"])


def test_every_fixture_file_has_cases() -> None:
    for fixture in FACTORIES:
        assert load_fixture(fixture)["cases"], f"{fixture}.json has no cases"
