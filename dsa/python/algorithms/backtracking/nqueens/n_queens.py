"""N-queens: place n queens on an n x n board so that no two attack each other.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable


def _search(n: int, on_solution: Callable[[list[int]], None]) -> None:
    """Run the backtracking search and call ``on_solution(columns)`` for every full placement.

    One queen per row, so rows never clash. ``columns[r]`` is the queen's column in row
    ``r``. Three boolean arrays make the safety check O(1):

    * ``col_used[c]``          - a queen is already in column ``c``;
    * ``diag_used[r + c]``     - a queen is on that "/" diagonal (``r + c`` is constant on it);
    * ``anti_used[r - c + n - 1]`` - a queen is on that "\\" diagonal (``r - c`` is constant).

    Rows are tried top to bottom and columns 0..n-1 in each row, so solutions arrive in
    lexicographic order. Recursion depth is ``n``.
    """
    if n < 0:
        raise ValueError("n must be >= 0")
    columns: list[int] = []
    col_used = [False] * n
    diag_used = [False] * (2 * n)
    anti_used = [False] * (2 * n)

    def place(row: int) -> None:
        if row == n:
            on_solution(columns)
            return
        for c in range(n):
            d, a = row + c, row - c + n - 1
            if col_used[c] or diag_used[d] or anti_used[a]:
                continue
            col_used[c] = diag_used[d] = anti_used[a] = True
            columns.append(c)
            place(row + 1)
            columns.pop()  # undo the choice before trying the next column
            col_used[c] = diag_used[d] = anti_used[a] = False

    place(0)


def n_queens_solutions(n: int) -> list[list[int]]:
    """Return every solution as the list of queen columns per row (row 0 first), sorted lexicographically.

    ``n == 0`` has exactly one solution, the empty board ``[[]]``; ``n`` = 2 and 3 have none.

    Raises:
        ValueError: if ``n < 0``.

    Complexity: O(n!) time in the worst case (far less in practice thanks to pruning),
    O(n) extra space plus the output.
    """
    solutions: list[list[int]] = []
    _search(n, lambda columns: solutions.append(list(columns)))  # copy: `columns` keeps changing
    return solutions


def n_queens_count(n: int) -> int:
    """Return the number of solutions (1, 1, 0, 0, 2, 10, 4, 40, 92 for n = 0..8) without storing them.

    Raises:
        ValueError: if ``n < 0``.

    Complexity: O(n!) time worst case, O(n) space.
    """
    count = 0

    def tally(_: list[int]) -> None:
        nonlocal count
        count += 1

    _search(n, tally)
    return count
