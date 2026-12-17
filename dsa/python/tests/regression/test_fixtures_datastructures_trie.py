"""Regression: replay datastructures/trie.json on a fresh ``Trie`` per case.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from datastructures.trie import Trie
from tests.support import load_fixture, op_script_cases
from tests.support_datastructures import replay_ds_script

pytestmark = pytest.mark.regression

FIXTURE = "datastructures/trie.json"


@pytest.mark.parametrize("case", op_script_cases(FIXTURE))
def test_trie_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(Trie(), case["ops"], case["expected"], case["name"])


def test_trie_fixture_has_cases() -> None:
    assert load_fixture(FIXTURE)["cases"]
