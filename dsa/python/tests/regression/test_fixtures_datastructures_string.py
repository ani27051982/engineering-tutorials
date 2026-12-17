"""Regression: replay datastructures/string.json: the ``builder`` op scripts and the five function keys.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from datastructures.string import (
    StringBuilder,
    is_anagram,
    longest_common_prefix,
    reverse_words,
    rle_decode,
    rle_encode,
)
from tests.support import load_fixture, op_script_cases
from tests.support_datastructures import check_function_case, function_cases, replay_ds_script

pytestmark = pytest.mark.regression

FIXTURE = "datastructures/string.json"


@pytest.mark.parametrize("case", op_script_cases(FIXTURE, key="builder"))
def test_string_builder_operation_script(case: dict[str, Any]) -> None:
    replay_ds_script(StringBuilder(), case["ops"], case["expected"], case["name"])


@pytest.mark.parametrize("case", function_cases(FIXTURE, "reverse_words"))
def test_reverse_words_fixture(case: dict[str, Any]) -> None:
    check_function_case(lambda: reverse_words(case["s"]), case["expected"], str(case))


@pytest.mark.parametrize("case", function_cases(FIXTURE, "is_anagram"))
def test_is_anagram_fixture(case: dict[str, Any]) -> None:
    check_function_case(lambda: is_anagram(case["a"], case["b"]), case["expected"], str(case))


@pytest.mark.parametrize("case", function_cases(FIXTURE, "rle_encode"))
def test_rle_encode_fixture(case: dict[str, Any]) -> None:
    check_function_case(lambda: rle_encode(case["s"]), case["expected"], str(case))


@pytest.mark.parametrize("case", function_cases(FIXTURE, "rle_decode"))
def test_rle_decode_fixture(case: dict[str, Any]) -> None:
    check_function_case(lambda: rle_decode(case["s"]), case["expected"], str(case))


@pytest.mark.parametrize("case", function_cases(FIXTURE, "longest_common_prefix"))
def test_longest_common_prefix_fixture(case: dict[str, Any]) -> None:
    check_function_case(lambda: longest_common_prefix(case["strings"]), case["expected"], str(case))


def test_string_fixture_has_all_keys() -> None:
    data = load_fixture(FIXTURE)
    for key in ("builder", "reverse_words", "is_anagram", "rle_encode", "rle_decode", "longest_common_prefix"):
        assert data[key], key
