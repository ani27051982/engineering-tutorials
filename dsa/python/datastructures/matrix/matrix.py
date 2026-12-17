"""An immutable integer matrix with the classic whole-matrix operations.

A matrix is stored as a list of rows. A *valid* matrix is either ``[]`` (0 x 0)
or a non-empty list of non-empty rows of equal length; ``[[]]`` and ragged rows
are rejected when the ``Matrix`` is built, so every method can rely on a clean
m x n shape. Every operation returns a NEW matrix (or a plain list); nothing
is changed in place.

Shapes to keep in mind (m rows, n columns):

* ``add``: m x n + m x n -> m x n (shapes must match);
* ``multiply``: (m x k) . (k x n) -> m x n, the INNER dimensions must agree;
* ``transpose``: m x n -> n x m;
* ``rotate_clockwise``: m x n -> n x m, ``out[j][m - 1 - i] = a[i][j]``;
* ``spiral_order``: a flat list of the m * n entries, walked from the outside in;
* ``search_sorted``: a staircase search in a matrix whose rows and columns ascend.

(The divide-and-conquer Strassen multiplication lives in
``algorithms/divideandconquer/strassen``.)

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


class Matrix:
    """Immutable m x n integer matrix built from a list of rows.

    Complexity: construction O(mn); ``add``, ``transpose``, ``rotate_clockwise``,
    ``spiral_order`` O(mn); ``multiply`` O(m * k * n); ``search_sorted`` O(m + n).
    """

    def __init__(self, rows: Sequence[Sequence[int]]) -> None:
        """Copy and validate ``rows``. O(mn).

        Raises:
            ValueError: for ``[[]]`` (a row with no columns) or ragged rows.
        """
        self._rows: list[list[int]] = [list(row) for row in rows]
        if self._rows:
            width = len(self._rows[0])
            if width == 0 or any(len(row) != width for row in self._rows):
                raise ValueError("not a rectangular matrix: rows must be non-empty and of equal length")

    @property
    def shape(self) -> tuple[int, int]:
        """Return ``(rows, columns)``; ``(0, 0)`` for the empty matrix."""
        return len(self._rows), len(self._rows[0]) if self._rows else 0

    def to_rows(self) -> list[list[int]]:
        """Return a copy of the rows (``[]`` for 0 x 0). O(mn)."""
        return [list(row) for row in self._rows]

    def add(self, other: Matrix) -> Matrix:
        """Return the element-wise sum. O(mn).

        Raises:
            ValueError: if the shapes differ.
        """
        if self.shape != other.shape:
            raise ValueError(f"cannot add {self.shape} and {other.shape}")
        return Matrix([[x + y for x, y in zip(row_a, row_b)] for row_a, row_b in zip(self._rows, other._rows)])

    def multiply(self, other: Matrix) -> Matrix:
        """Return the product ``self . other``: (m x k) . (k x n) -> m x n. O(mkn).

        ``out[i][j] = sum(self[i][t] * other[t][j] for t in range(k))``. The
        loop order i, t, j walks both inputs row by row (cache-friendly in
        languages with real arrays). ``[] . []`` is ``[]``.

        Raises:
            ValueError: if ``columns(self) != rows(other)``.
        """
        m, k = self.shape
        k2, n = other.shape
        if k != k2:
            raise ValueError(f"inner dimensions differ: {self.shape} . {other.shape}")
        out = [[0] * n for _ in range(m)]
        for i in range(m):
            for t in range(k):
                factor = self._rows[i][t]
                for j in range(n):
                    out[i][j] += factor * other._rows[t][j]
        return Matrix(out)

    def transpose(self) -> Matrix:
        """Return the n x m matrix with ``out[j][i] = a[i][j]``. O(mn)."""
        m, n = self.shape
        return Matrix([[self._rows[i][j] for i in range(m)] for j in range(n)])

    def rotate_clockwise(self) -> Matrix:
        """Return a NEW matrix rotated 90 degrees clockwise: m x n -> n x m. O(mn).

        ``out[j][m - 1 - i] = a[i][j]``: the first column, read bottom-up,
        becomes the first row. For a rectangle the dimensions swap; the
        in-place "transpose then reverse each row" trick only works for squares.
        """
        m, n = self.shape
        return Matrix([[self._rows[m - 1 - r][j] for r in range(m)] for j in range(n)])

    def spiral_order(self) -> list[int]:
        """Return the entries in clockwise spiral order, from the outside in. O(mn).

        Each lap walks the top row left->right, the right column down, the
        bottom row right->left and the left column up, then shrinks the four
        bounds. When only one row (or column) is left, it is walked ONCE: the
        bottom/left legs are skipped when they would retrace it.
        """
        out: list[int] = []
        if not self._rows:
            return out
        top, bottom = 0, len(self._rows) - 1
        left, right = 0, len(self._rows[0]) - 1
        while top <= bottom and left <= right:
            for j in range(left, right + 1):
                out.append(self._rows[top][j])
            for i in range(top + 1, bottom + 1):
                out.append(self._rows[i][right])
            if top < bottom:  # a separate bottom row exists
                for j in range(right - 1, left - 1, -1):
                    out.append(self._rows[bottom][j])
            if left < right:  # a separate left column exists
                for i in range(bottom - 1, top, -1):
                    out.append(self._rows[i][left])
            top, bottom, left, right = top + 1, bottom - 1, left + 1, right - 1
        return out

    def search_sorted(self, target: int) -> list[int]:
        """Find ``target`` in a matrix whose rows and columns ascend: ``[row, col]`` or ``[-1, -1]``. O(m + n).

        Staircase walk from the top-right corner: equal -> found; larger than
        the target -> everything below in this column is larger too, so move
        LEFT; smaller -> everything to the left in this row is smaller, so move
        DOWN. Each step discards a row or a column. With duplicates the first
        position this walk meets is returned.
        """
        if not self._rows:
            return [-1, -1]
        row, col = 0, len(self._rows[0]) - 1
        while row < len(self._rows) and col >= 0:
            value = self._rows[row][col]
            if value == target:
                return [row, col]
            if value > target:
                col -= 1
            else:
                row += 1
        return [-1, -1]

    def __eq__(self, other: object) -> bool:
        """Two matrices are equal when their rows are equal."""
        return isinstance(other, Matrix) and self._rows == other._rows

    def __hash__(self) -> int:
        """Hash consistent with ``__eq__`` (the matrix is immutable)."""
        return hash(tuple(tuple(row) for row in self._rows))

    def __repr__(self) -> str:
        """Debug view: the rows."""
        return f"Matrix({self._rows!r})"


def main() -> None:
    """Show the whole-matrix operations on a 2 x 3 matrix and a sorted 3 x 3 one.

    Run from ``dsa/python``::

        python3 -m datastructures.matrix.matrix
    """
    print("== Matrix ==")
    a = Matrix([[1, 2, 3], [4, 5, 6]])
    print(f"a = {a.to_rows()} (shape {a.shape})")
    print(f"a.add(a) -> {a.add(a).to_rows()}")
    print(f"a.transpose() -> {a.transpose().to_rows()}")
    # (2 x 3) . (3 x 2) -> 2 x 2: the inner dimensions (3 and 3) must agree.
    print(f"a.multiply(a.transpose()) -> {a.multiply(a.transpose()).to_rows()}")
    print(f"a.rotate_clockwise() -> {a.rotate_clockwise().to_rows()}")
    print(f"a.spiral_order() -> {a.spiral_order()}")
    sorted_rows = Matrix([[1, 4, 7], [2, 5, 8], [3, 6, 9]])
    print(f"search_sorted(6) in {sorted_rows.to_rows()} -> {sorted_rows.search_sorted(6)}")
    print(f"search_sorted(10) -> {sorted_rows.search_sorted(10)}")
    print(f"Matrix([]) -> shape {Matrix([]).shape}, spiral_order() {Matrix([]).spiral_order()}")
    try:
        a.multiply(a)
    except ValueError as error:
        print(f"a.multiply(a) -> error: {error}")
    try:
        Matrix([[1, 2], [3]])
    except ValueError as error:
        print(f"Matrix([[1, 2], [3]]) -> error: {error}")


if __name__ == "__main__":
    main()
