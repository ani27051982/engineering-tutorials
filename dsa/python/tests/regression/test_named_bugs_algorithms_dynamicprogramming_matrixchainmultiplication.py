"""Named regressions for matrix chain multiplication.

The test name states the bug. If one of these fails, read its docstring before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from algorithms.dynamicprogramming.matrixchainmultiplication import matrix_chain

pytestmark = pytest.mark.regression


def test_matrix_chain_takes_the_smallest_optimal_split() -> None:
    """Replacing on <= keeps the LAST optimal k: '((A1A2)A3)' instead of '(A1(A2A3))'."""
    assert matrix_chain([10, 10, 10, 10])["parenthesization"] == "(A1(A2A3))"
    assert matrix_chain([2, 2, 2, 2, 2])["parenthesization"] == "(A1(A2(A3A4)))"


def test_matrix_chain_uses_dims_k_as_the_shared_dimension() -> None:
    """Off-by-one between the dims index and the matrix index gives the wrong CLRS cost."""
    assert matrix_chain([30, 35, 15, 5, 10, 20, 25])["cost"] == 15125


def test_matrix_chain_overflowing_split_is_not_chosen() -> None:
    """In 64-bit integers the 2^66 of A2A3 wraps to 0, so the worst order looks cheapest."""
    d = 2**22
    assert matrix_chain([1, d, d, d]) == {"cost": 2**45, "parenthesization": "((A1A2)A3)"}


def test_matrix_chain_rejects_zero_dimension() -> None:
    """A zero dimension would silently give cost 0."""
    with pytest.raises(ValueError):
        matrix_chain([10, 0, 5])
