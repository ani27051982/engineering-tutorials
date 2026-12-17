"""Regression: replay datastructures/matrix.json (six function keys).

An invalid input matrix (``[[]]`` or ragged rows) is rejected when the
``Matrix`` is built, so the whole call, construction included, must fail.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from datastructures.matrix import Matrix
from tests.support import load_fixture
from tests.support_datastructures import check_function_case, function_cases

pytestmark = pytest.mark.regression

FIXTURE = "datastructures/matrix.json"


@pytest.mark.parametrize("case", function_cases(FIXTURE, "add"))
def test_matrix_add_fixture(case: dict[str, Any]) -> None:
    check_function_case(lambda: Matrix(case["a"]).add(Matrix(case["b"])).to_rows(), case["expected"], str(case))


@pytest.mark.parametrize("case", function_cases(FIXTURE, "multiply"))
def test_matrix_multiply_fixture(case: dict[str, Any]) -> None:
    check_function_case(lambda: Matrix(case["a"]).multiply(Matrix(case["b"])).to_rows(), case["expected"], str(case))


@pytest.mark.parametrize("case", function_cases(FIXTURE, "transpose"))
def test_matrix_transpose_fixture(case: dict[str, Any]) -> None:
    check_function_case(lambda: Matrix(case["a"]).transpose().to_rows(), case["expected"], str(case))


@pytest.mark.parametrize("case", function_cases(FIXTURE, "rotate_clockwise"))
def test_matrix_rotate_clockwise_fixture(case: dict[str, Any]) -> None:
    check_function_case(lambda: Matrix(case["a"]).rotate_clockwise().to_rows(), case["expected"], str(case))


@pytest.mark.parametrize("case", function_cases(FIXTURE, "spiral_order"))
def test_matrix_spiral_order_fixture(case: dict[str, Any]) -> None:
    check_function_case(lambda: Matrix(case["a"]).spiral_order(), case["expected"], str(case))


@pytest.mark.parametrize("case", function_cases(FIXTURE, "search_sorted"))
def test_matrix_search_sorted_fixture(case: dict[str, Any]) -> None:
    check_function_case(lambda: Matrix(case["a"]).search_sorted(case["target"]), case["expected"], str(case))


def test_matrix_fixture_has_all_keys() -> None:
    data = load_fixture(FIXTURE)
    for key in ("add", "multiply", "transpose", "rotate_clockwise", "spiral_order", "search_sorted"):
        assert data[key], key
