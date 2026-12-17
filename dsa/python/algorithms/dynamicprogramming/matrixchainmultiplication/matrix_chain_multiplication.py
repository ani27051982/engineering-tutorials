"""Matrix chain multiplication: cheapest parenthesisation by interval DP.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence
from typing import TypedDict


class MatrixChainResult(TypedDict):
    """Result of :func:`matrix_chain`: the minimum cost and one optimal bracketing.

    A plain dict at run time, so it compares equal to the JSON fixture object.
    """

    cost: int
    parenthesization: str


def matrix_chain(dims: Sequence[int]) -> MatrixChainResult:
    """Return the fewest scalar multiplications for ``A1 A2 ... An`` and the bracketing that achieves it.

    Matrix ``Ai`` (1-based, ``n = len(dims) - 1``) has shape ``dims[i-1] x dims[i]``, so
    multiplying a ``p x q`` block by a ``q x r`` block costs ``p * q * r``.

    Interval DP: ``cost[i][j]`` = cheapest way to compute ``Ai..Aj``. The last
    multiplication splits the chain after some ``k`` (``i <= k < j``):
    ``cost[i][j] = min(cost[i][k] + cost[k+1][j] + dims[i-1] * dims[k] * dims[j])``.
    ``dims[k]`` is the dimension shared by ``Ak`` and ``A(k+1)``. Sub-chains are filled by
    increasing length, so both halves are ready when a chain needs them.

    Tie-break (makes the bracketing unique): ``k`` is scanned upwards and replaced only
    on a *strictly* smaller cost, so the smallest optimal split wins. Every product of two
    or more matrices gets exactly one pair of parentheses: ``"A1"``, ``"(A1A2)"``,
    ``"((A1A2)A3)"``.

    Raises:
        ValueError: if there is no matrix (``len(dims) < 2``) or a dimension is ``<= 0``.

    Complexity: O(n^3) time, O(n^2) space.
    """
    if len(dims) < 2:
        raise ValueError("need at least one matrix (two dimensions)")
    if any(d <= 0 for d in dims):
        raise ValueError("matrix dimensions must be positive")
    n = len(dims) - 1
    # 1-based tables; cost[i][i] = 0 (a single matrix needs no multiplication).
    cost = [[0] * (n + 1) for _ in range(n + 1)]
    split = [[0] * (n + 1) for _ in range(n + 1)]
    for length in range(2, n + 1):
        for i in range(1, n - length + 2):
            j = i + length - 1
            best_cost, best_k = -1, i
            for k in range(i, j):
                c = cost[i][k] + cost[k + 1][j] + dims[i - 1] * dims[k] * dims[j]
                if best_cost < 0 or c < best_cost:  # strict: keep the smallest k on ties
                    best_cost, best_k = c, k
            cost[i][j], split[i][j] = best_cost, best_k

    def bracket(i: int, j: int) -> str:
        """Rebuild the bracketing of ``Ai..Aj`` from the recorded split points (depth <= n)."""
        if i == j:
            return f"A{i}"
        k = split[i][j]
        return "(" + bracket(i, k) + bracket(k + 1, j) + ")"

    return {"cost": cost[1][n], "parenthesization": bracket(1, n)}


def main() -> None:
    """Find the cheapest bracketing of a matrix chain, then an empty chain.

    Run from ``dsa/python``::

        python3 -m algorithms.dynamicprogramming.matrixchainmultiplication.matrix_chain_multiplication
    """
    print("== Matrix chain multiplication ==")
    # dims [10, 30, 5, 60] means A1 is 10x30, A2 is 30x5, A3 is 5x60.
    # (A1 A2) A3 costs 10*30*5 + 10*5*60 = 4500; A1 (A2 A3) costs 27000.
    print(f"matrix_chain([10, 30, 5, 60]) -> {matrix_chain([10, 30, 5, 60])}")
    print(f"matrix_chain([40, 20, 30, 10, 30]) -> {matrix_chain([40, 20, 30, 10, 30])}")
    print(f"matrix_chain([5, 7]) -> {matrix_chain([5, 7])} (one matrix, nothing to multiply)")
    try:
        matrix_chain([5])
    except ValueError as error:
        print(f"matrix_chain([5]) -> error: {error}")


if __name__ == "__main__":
    main()
