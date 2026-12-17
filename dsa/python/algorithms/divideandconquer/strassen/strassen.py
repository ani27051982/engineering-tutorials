"""Strassen's matrix multiplication: seven half-size products instead of eight.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence

Matrix = list[list[int]]


def _check_rectangle(m: Sequence[Sequence[int]], name: str) -> None:
    """Raise ``ValueError`` unless ``m`` is a non-empty rectangle."""
    if not m or not m[0]:
        raise ValueError(f"{name} must not be empty")
    if any(len(row) != len(m[0]) for row in m):
        raise ValueError(f"{name} has rows of different lengths")


def _add(x: Matrix, y: Matrix) -> Matrix:
    """Element-wise ``x + y``."""
    return [[p + q for p, q in zip(rx, ry)] for rx, ry in zip(x, y)]


def _sub(x: Matrix, y: Matrix) -> Matrix:
    """Element-wise ``x - y``."""
    return [[p - q for p, q in zip(rx, ry)] for rx, ry in zip(x, y)]


def _quadrant(m: Matrix, row: int, col: int, half: int) -> Matrix:
    """Return the ``half x half`` block of ``m`` at block position ``(row, col)``, each 0 or 1."""
    return [r[col * half:(col + 1) * half] for r in m[row * half:(row + 1) * half]]


def _multiply_square(x: Matrix, y: Matrix) -> Matrix:
    """Multiply two ``s x s`` matrices, ``s`` a power of two, recursing down to 1x1."""
    size = len(x)
    if size == 1:
        return [[x[0][0] * y[0][0]]]
    h = size // 2
    a11, a12, a21, a22 = (_quadrant(x, r, c, h) for r, c in ((0, 0), (0, 1), (1, 0), (1, 1)))
    b11, b12, b21, b22 = (_quadrant(y, r, c, h) for r, c in ((0, 0), (0, 1), (1, 0), (1, 1)))
    # Seven products (the naive block method needs eight).
    m1 = _multiply_square(_add(a11, a22), _add(b11, b22))
    m2 = _multiply_square(_add(a21, a22), b11)
    m3 = _multiply_square(a11, _sub(b12, b22))
    m4 = _multiply_square(a22, _sub(b21, b11))
    m5 = _multiply_square(_add(a11, a12), b22)
    m6 = _multiply_square(_sub(a21, a11), _add(b11, b12))
    m7 = _multiply_square(_sub(a12, a22), _add(b21, b22))
    c11 = _add(_sub(_add(m1, m4), m5), m7)  # M1 + M4 - M5 + M7
    c12 = _add(m3, m5)  # M3 + M5
    c21 = _add(m2, m4)  # M2 + M4
    c22 = _add(_add(_sub(m1, m2), m3), m6)  # M1 - M2 + M3 + M6
    top = [left + right for left, right in zip(c11, c12)]
    bottom = [left + right for left, right in zip(c21, c22)]
    return top + bottom


def strassen(a: Sequence[Sequence[int]], b: Sequence[Sequence[int]]) -> Matrix:
    """Return the integer matrix product ``a x b`` (``rows(a) x cols(b)``) computed with Strassen's method.

    Split each matrix into four half-size blocks. The naive block product needs eight
    block multiplications; Strassen's identities need only seven (M1..M7) plus extra
    additions, giving T(n) = 7T(n/2) + O(n^2).

    Both operands are zero-padded to ``s x s``, where ``s`` is the smallest power of two
    ``>= max(rows(a), cols(a), cols(b))``, so every split is even; the padding contributes
    only zeros, and the result is cut back to ``rows(a) x cols(b)``. The recursion goes all
    the way to 1x1 (no cut-over to the naive product), which is slow in Python but shows
    the algorithm unchanged; real implementations switch to the naive product below
    roughly 64x64.

    Raises:
        ValueError: if either matrix is empty (``[]`` or ``[[]]``) or ragged, or
            ``cols(a) != rows(b)``.

    Complexity: O(n^log2(7)) ≈ O(n^2.81) time, O(n^2) extra space per level,
    O(log n) recursion depth.
    """
    _check_rectangle(a, "a")
    _check_rectangle(b, "b")
    if len(a[0]) != len(b):
        raise ValueError(f"cannot multiply {len(a)}x{len(a[0])} by {len(b)}x{len(b[0])}")
    rows, cols = len(a), len(b[0])
    size = 1
    while size < max(rows, len(a[0]), cols):
        size *= 2

    def pad(m: Sequence[Sequence[int]]) -> Matrix:
        padded = [list(r) + [0] * (size - len(r)) for r in m]
        return padded + [[0] * size for _ in range(size - len(m))]

    full = _multiply_square(pad(a), pad(b))
    return [row[:cols] for row in full[:rows]]  # strip the padding


def main() -> None:
    """Multiply matrices with seven sub-products instead of eight, then mismatched shapes.

    Run from ``dsa/python``::

        python3 -m algorithms.divideandconquer.strassen.strassen
    """
    print("== Strassen matrix multiplication ==")
    a = [[1, 2], [3, 4]]
    b = [[5, 6], [7, 8]]
    print(f"strassen({a}, {b}) -> {strassen(a, b)}")
    # Non-square and odd sizes are padded with zeros up to a power of two, then trimmed.
    c = [[1, 2, 3], [4, 5, 6]]
    d = [[7, 8], [9, 10], [11, 12]]
    print(f"strassen({c}, {d}) -> {strassen(c, d)}")
    print(f"strassen([[3]], [[4]]) -> {strassen([[3]], [[4]])}")
    try:
        strassen(c, c)
    except ValueError as error:
        print(f"strassen(2x3, 2x3) -> error: {error}")


if __name__ == "__main__":
    main()
