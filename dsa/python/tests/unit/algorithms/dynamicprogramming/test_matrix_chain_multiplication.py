"""Unit tests for :mod:`algorithms.dynamicprogramming.matrixchainmultiplication`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.dynamicprogramming.matrixchainmultiplication import matrix_chain

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("dims", "cost", "parenthesization"),
    [
        ([10, 20], 0, "A1"),
        ([10, 20, 30], 6000, "(A1A2)"),
        ([40, 20, 30, 10, 30], 26000, "((A1(A2A3))A4)"),
        ([30, 35, 15, 5, 10, 20, 25], 15125, "((A1(A2A3))((A4A5)A6))"),
        ([10, 10, 10, 10], 2000, "(A1(A2A3))"),
        ([2, 2, 2, 2, 2], 24, "(A1(A2(A3A4)))"),
    ],
)
def test_matrix_chain(dims: list[int], cost: int, parenthesization: str) -> None:
    assert matrix_chain(dims) == {"cost": cost, "parenthesization": parenthesization}


@pytest.mark.parametrize("dims", [[], [5], [10, 0, 5], [-1, 3], [3, 4, -2]])
def test_matrix_chain_rejects_bad_dimensions(dims: list[int]) -> None:
    with pytest.raises(ValueError):
        matrix_chain(dims)


def test_every_matrix_appears_once_in_order() -> None:
    result = matrix_chain([5, 4, 6, 2, 7, 3])
    names = result["parenthesization"].replace("(", "").replace(")", "")
    assert names == "A1A2A3A4A5"
    assert result["parenthesization"].count("(") == 4  # n - 1 products
