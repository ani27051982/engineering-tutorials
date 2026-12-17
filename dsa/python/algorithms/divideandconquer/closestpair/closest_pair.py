"""Closest pair of points in the plane by divide and conquer.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence

Point = tuple[int, int]


def _squared_distance(p: Point, q: Point) -> int:
    """Return the squared Euclidean distance; integers stay exact (no square root)."""
    return (p[0] - q[0]) ** 2 + (p[1] - q[1]) ** 2


def closest_pair(points: Sequence[Sequence[int]]) -> int:
    """Return the **squared** distance between the two closest of the given integer points.

    Squared, so the answer is an exact integer. Duplicate points give 0.

    1. Sort the points by ``x`` (then ``y``) once.
    2. Split at the middle point; solve the left and right halves recursively;
       ``best`` = the smaller answer. Each call also returns its points sorted by ``y``,
       built by merging the halves' ``y``-sorted lists (as in merge sort), so no level
       has to sort again.
    3. A closer pair would have to straddle the split line, so only points with
       ``(x - mid_x)^2 < best`` (the "strip") matter. Walk the strip in ``y`` order and
       compare each point with the following ones while their ``dy^2 < best``. A packing
       argument shows at most 7 followers can pass that test, so the strip costs O(n).
    4. Ranges of at most 3 points are solved by brute force.

    Raises:
        ValueError: with fewer than 2 points.

    Complexity: O(n log n) time (T(n) = 2T(n/2) + O(n) after the initial sort), O(n) space,
    O(log n) recursion depth. Brute force is O(n^2).
    """
    if len(points) < 2:
        raise ValueError("need at least two points")
    by_x: list[Point] = sorted((p[0], p[1]) for p in points)

    def solve(lo: int, hi: int) -> tuple[int, list[Point]]:
        """Closest squared distance among ``by_x[lo:hi]`` (at least 2 points) and those points sorted by y."""
        if hi - lo <= 3:
            chunk = by_x[lo:hi]
            best = min(_squared_distance(p, q) for i, p in enumerate(chunk) for q in chunk[i + 1:])
            return best, sorted(chunk, key=lambda p: p[1])
        mid = (lo + hi) // 2
        mid_x = by_x[mid][0]
        best_left, left = solve(lo, mid)
        best_right, right = solve(mid, hi)
        best = min(best_left, best_right)
        by_y = _merge_by_y(left, right)
        strip = [p for p in by_y if (p[0] - mid_x) ** 2 < best]
        for i in range(len(strip)):
            for j in range(i + 1, len(strip)):
                if (strip[j][1] - strip[i][1]) ** 2 >= best:
                    break  # sorted by y: every later point is even further away vertically
                best = min(best, _squared_distance(strip[i], strip[j]))
        return best, by_y

    return solve(0, len(by_x))[0]


def _merge_by_y(left: list[Point], right: list[Point]) -> list[Point]:
    """Merge two lists that are sorted by ``y`` into one sorted by ``y`` (the merge step of merge sort)."""
    merged: list[Point] = []
    i = j = 0
    while i < len(left) and j < len(right):
        if left[i][1] <= right[j][1]:
            merged.append(left[i])
            i += 1
        else:
            merged.append(right[j])
            j += 1
    merged.extend(left[i:])
    merged.extend(right[j:])
    return merged


def main() -> None:
    """Find the closest pair of points by splitting the plane, then too few points.

    Run from ``dsa/python``::

        python3 -m algorithms.divideandconquer.closestpair.closest_pair
    """
    print("== Closest pair of points ==")
    points = [[2, 3], [12, 30], [40, 50], [5, 1], [12, 10], [3, 4]]
    # The result is the SQUARED distance: it stays an exact integer, no square root needed.
    print(f"closest_pair({points}) -> {closest_pair(points)} ([2, 3] and [3, 4]: 1^2 + 1^2)")
    print(
        f"closest_pair([[0, 0], [0, 0], [9, 9]]) -> {closest_pair([[0, 0], [0, 0], [9, 9]])} "
        "(duplicate points)"
    )
    try:
        closest_pair([[1, 1]])
    except ValueError as error:
        print(f"closest_pair([[1, 1]]) -> error: {error}")


if __name__ == "__main__":
    main()
