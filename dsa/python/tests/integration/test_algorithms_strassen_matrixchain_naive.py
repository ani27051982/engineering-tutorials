"""Integration: Strassen agrees with naive multiplication, and the matrix-chain plan is consistent.

* Strassen's product equals a plain triple-loop product on seeded random rectangles;
* multiplying a chain in the bracketing chosen by ``matrix_chain`` (with Strassen) gives
  the same matrix as left-to-right multiplication (associativity), and the chosen cost
  never exceeds the left-to-right cost.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random
import re

import pytest

from algorithms.divideandconquer.strassen import strassen
from algorithms.dynamicprogramming.matrixchainmultiplication import matrix_chain

pytestmark = pytest.mark.integration

Matrix = list[list[int]]


def naive_multiply(a: Matrix, b: Matrix) -> Matrix:
    """Textbook O(n^3) product."""
    return [[sum(a[i][k] * b[k][j] for k in range(len(b))) for j in range(len(b[0]))] for i in range(len(a))]


def random_matrix(rng: random.Random, rows: int, cols: int) -> Matrix:
    return [[rng.randint(-5, 5) for _ in range(cols)] for _ in range(rows)]


@pytest.mark.parametrize("seed", range(30))
def test_strassen_matches_naive(seed: int) -> None:
    rng = random.Random(seed)
    r, k, c = rng.randint(1, 12), rng.randint(1, 12), rng.randint(1, 12)
    a, b = random_matrix(rng, r, k), random_matrix(rng, k, c)
    assert strassen(a, b) == naive_multiply(a, b)


def evaluate(bracketing: str, matrices: list[Matrix]) -> Matrix:
    """Evaluate a bracketing such as '((A1A2)A3)' with Strassen, using an explicit stack."""
    stack: list[Matrix | str] = []
    for token in re.findall(r"\(|\)|A\d+", bracketing):
        if token == ")":
            right, left, opening = stack.pop(), stack.pop(), stack.pop()
            assert opening == "(" and not isinstance(left, str) and not isinstance(right, str)
            stack.append(strassen(left, right))
        elif token == "(":
            stack.append(token)
        else:
            stack.append(matrices[int(token[1:]) - 1])
    (result,) = stack
    assert not isinstance(result, str)
    return result


@pytest.mark.parametrize("seed", range(15))
def test_chain_bracketing_gives_the_same_product_at_no_greater_cost(seed: int) -> None:
    rng = random.Random(500 + seed)
    dims = [rng.randint(1, 6) for _ in range(rng.randint(2, 6))]
    matrices = [random_matrix(rng, dims[i], dims[i + 1]) for i in range(len(dims) - 1)]
    left_to_right = matrices[0]
    left_to_right_cost = 0
    for i, m in enumerate(matrices[1:], start=1):
        left_to_right_cost += dims[0] * dims[i] * dims[i + 1]
        left_to_right = naive_multiply(left_to_right, m)
    plan = matrix_chain(dims)
    assert evaluate(plan["parenthesization"], matrices) == left_to_right
    assert plan["cost"] <= left_to_right_cost
