"""A* search on a 4-neighbour grid with the Manhattan-distance heuristic.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
from collections.abc import Sequence

#: Neighbour order: up, down, left, right. Each move costs 1; no diagonals.
MOVES: tuple[tuple[int, int], ...] = ((-1, 0), (1, 0), (0, -1), (0, 1))
OPEN, WALL = ".", "#"


def astar_grid(grid: Sequence[str], start: Sequence[int], goal: Sequence[int]) -> int:
    """Return the number of moves on a shortest path from ``start`` to ``goal``, or -1 if there is none.

    ``grid`` is a list of equal-length strings, ``'.'`` open and ``'#'`` wall;
    ``start`` and ``goal`` are ``[row, col]`` with row 0 the first string.

    A* is Dijkstra ordered by ``f = g + h`` instead of ``g``: ``g`` is the cost so
    far, ``h`` an estimate of the cost still to go. Here ``h`` is the Manhattan
    distance ``|row - goal_row| + |col - goal_col|``, which never overestimates
    (each move changes it by at most 1), i.e. it is *admissible*, and is
    *consistent*. With a consistent heuristic the first time the goal is popped
    its ``g`` is optimal, so we can stop there. With ``h = 0`` this is exactly
    Dijkstra; a good ``h`` steers the search toward the goal and expands fewer cells.

    Heap entries are ``(f, h, counter, g, row, col)``; the counter makes order
    deterministic, and stale entries (a shorter ``g`` was found later) are
    skipped when popped. Only the LENGTH is returned, so tie-breaks never matter.

    Rules: ``start == goal`` (open) -> 0; ``start`` or ``goal`` on a wall -> -1
    (no path, not an error).

    Raises:
        ValueError: if the grid is empty, its rows differ in length, or it
            contains a character other than ``'.'`` and ``'#'``.
        IndexError: if ``start`` or ``goal`` lies outside the grid.

    Complexity: O(R*C log(R*C)) time, O(R*C) space for ``R x C`` cells.
    """
    if not grid or not grid[0]:
        raise ValueError("grid must have at least one cell")
    cols = len(grid[0])
    for row in grid:
        if len(row) != cols:
            raise ValueError("grid rows must all have the same length")
        if any(cell not in (OPEN, WALL) for cell in row):
            raise ValueError("grid cells must be '.' or '#'")
    rows = len(grid)
    for r, c in (start, goal):
        if not (0 <= r < rows and 0 <= c < cols):
            raise IndexError(f"cell ({r}, {c}) is outside the {rows}x{cols} grid")
    (sr, sc), (gr, gc) = start, goal
    if grid[sr][sc] == WALL or grid[gr][gc] == WALL:
        return -1

    def heuristic(r: int, c: int) -> int:
        return abs(r - gr) + abs(c - gc)

    best_g: dict[tuple[int, int], int] = {(sr, sc): 0}
    counter = 0
    heap: list[tuple[int, int, int, int, int, int]] = [(heuristic(sr, sc), heuristic(sr, sc), counter, 0, sr, sc)]
    while heap:
        _, _, _, g, r, c = heapq.heappop(heap)
        if g > best_g[(r, c)]:
            continue  # stale entry: (r, c) was reached more cheaply later
        if (r, c) == (gr, gc):
            return g  # consistent heuristic: the first pop of the goal is optimal
        for dr, dc in MOVES:
            nr, nc = r + dr, c + dc
            if not (0 <= nr < rows and 0 <= nc < cols) or grid[nr][nc] == WALL:
                continue
            known = best_g.get((nr, nc))
            if known is None or g + 1 < known:
                best_g[(nr, nc)] = g + 1
                counter += 1
                h = heuristic(nr, nc)
                heapq.heappush(heap, (g + 1 + h, h, counter, g + 1, nr, nc))
    return -1


def main() -> None:
    """Find shortest path lengths on a grid with walls, then a start outside the grid.

    Run from ``dsa/python``::

        python3 -m algorithms.shortestpath.astar.astar
    """
    print("== A* on a grid ==")
    grid = [
        "....#",
        ".##.#",
        "...#.",
        "#....",
    ]
    for line in grid:
        print(f"  {line}")
    # Manhattan distance never overestimates, so the first time the goal is popped its cost is optimal.
    print(f"astar_grid(grid, [0, 0], [3, 4]) -> {astar_grid(grid, [0, 0], [3, 4])}")
    print(f"astar_grid(grid, [0, 0], [0, 0]) -> {astar_grid(grid, [0, 0], [0, 0])} (start is the goal)")
    print(f"astar_grid(['.#.'], [0, 0], [0, 2]) -> {astar_grid(['.#.'], [0, 0], [0, 2])} (walled off)")
    try:
        astar_grid(grid, [0, 0], [9, 9])
    except IndexError as error:
        print(f"astar_grid(grid, [0, 0], [9, 9]) -> error: {error}")


if __name__ == "__main__":
    main()
