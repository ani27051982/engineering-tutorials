"""Rat in a maze: every simple path from the top-left to the bottom-right cell.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence

#: Moves in the order they are tried: down, left, right, up (alphabetical, so paths come out sorted).
MOVES: tuple[tuple[str, int, int], ...] = (("D", 1, 0), ("L", 0, -1), ("R", 0, 1), ("U", -1, 0))


def rat_in_maze(grid: Sequence[Sequence[int]]) -> list[str]:
    """Return every simple path from ``(0, 0)`` to the bottom-right cell through open cells, sorted.

    ``grid[r][c] == 1`` is open, ``0`` is a wall; grids may be rectangular. A path is a
    string of moves ``D`` (row + 1), ``L`` (col - 1), ``R`` (col + 1), ``U`` (row - 1).

    Backtracking: mark a cell as visited on entry, try the four moves in D, L, R, U
    order, and unmark it on exit so other paths may pass through it. The mark keeps each
    path simple (no cell twice), which also guarantees termination.

    A blocked start or end gives ``[]``; a 1x1 open grid gives ``[""]`` (the empty path).

    Raises:
        ValueError: for an empty grid or empty first row, ragged rows, or a cell other than 0/1.

    Complexity: O(4^(rows * cols)) time in the worst case (exponential: the number of
    simple paths explodes), O(rows * cols) space. Recursion depth <= rows * cols.
    """
    if not grid or not grid[0]:
        raise ValueError("grid must have at least one cell")
    cols = len(grid[0])
    if any(len(row) != cols for row in grid):
        raise ValueError("grid rows must all have the same length")
    if any(value not in (0, 1) for row in grid for value in row):
        raise ValueError("cells must be 0 or 1")
    rows = len(grid)
    visited = [[False] * cols for _ in range(rows)]
    paths: list[str] = []
    moves: list[str] = []

    def walk(r: int, c: int) -> None:
        if r == rows - 1 and c == cols - 1:
            paths.append("".join(moves))
            return
        visited[r][c] = True
        for name, dr, dc in MOVES:
            nr, nc = r + dr, c + dc
            if 0 <= nr < rows and 0 <= nc < cols and grid[nr][nc] == 1 and not visited[nr][nc]:
                moves.append(name)
                walk(nr, nc)
                moves.pop()
        visited[r][c] = False  # unmark: another path may use this cell

    if grid[0][0] == 1 and grid[rows - 1][cols - 1] == 1:
        walk(0, 0)
    return sorted(paths)


def main() -> None:
    """Find every simple path through a small maze, show blocked and 1x1 mazes, then a bad cell.

    Run from ``dsa/python``::

        python3 -m algorithms.backtracking.ratinamaze.rat_in_maze
    """
    print("== Rat in a maze ==")
    maze = [
        [1, 0, 0, 0],
        [1, 1, 0, 1],
        [1, 1, 0, 0],
        [0, 1, 1, 1],
    ]
    # Moves: D(own), L(eft), R(ight), U(p). A cell is unmarked on the way back so other paths can use it.
    print(f"rat_in_maze(maze) -> {rat_in_maze(maze)}")
    print(f"rat_in_maze([[1, 0], [0, 1]]) -> {rat_in_maze([[1, 0], [0, 1]])} (no way through)")
    print(f"rat_in_maze([[1]]) -> {rat_in_maze([[1]])} (already there: the empty path)")
    try:
        rat_in_maze([[1, 2]])
    except ValueError as error:
        print(f"rat_in_maze([[1, 2]]) -> error: {error}")


if __name__ == "__main__":
    main()
