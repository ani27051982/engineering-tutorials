"""Shell sort: insertion sort over shrinking gaps (Shell's gaps n/2, n/4, ..., 1).

Returns a NEW list; the input is never mutated.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence
from typing import Any, Protocol, TypeVar


class Comparable(Protocol):
    """Anything that can be ordered with ``<`` (ints, floats, strings, tuples...).

    Each algorithm file repeats this small protocol on purpose, so that every
    lesson can be read on its own.
    """

    def __lt__(self, other: Any, /) -> bool:
        """Return ``self < other``."""
        ...


C = TypeVar("C", bound=Comparable)


def shell_gaps(n: int) -> list[int]:
    """Return Shell's original gap sequence for ``n`` elements: ``n // 2, n // 4, ..., 1``.

    Empty for ``n < 2`` (nothing to sort). The last gap is always 1, which is
    what makes Shell sort correct for any gap sequence: the final pass is a plain
    insertion sort. Complexity: O(log n).
    """
    gaps: list[int] = []
    gap = n // 2
    while gap > 0:
        gaps.append(gap)
        gap //= 2
    return gaps


def shell_sort(items: Sequence[C]) -> list[C]:
    """Return a new list with ``items`` in ascending order, using Shell sort.

    For each gap ``g`` in :func:`shell_gaps`, run an insertion sort on every
    "gap-strided" sub-list ``a[k], a[k + g], a[k + 2g], ...``. Invariant: after
    the pass with gap ``g`` the list is ``g``-sorted (``a[i - g] <= a[i]`` for all
    ``i >= g``). Large gaps move far-away elements in a few long jumps, so by the
    time the final gap-1 pass (a plain insertion sort) runs, the list is nearly
    sorted and that pass is cheap.

    Long jumps can carry an element past an equal one, so Shell sort is NOT stable.
    Better gap sequences (Knuth 1, 4, 13, ..., Ciura) give the same output faster.

    Complexity: O(n^2) worst with Shell's gaps (about O(n^1.5) in practice);
    O(1) extra space besides the output copy. Not stable.
    """
    out = list(items)
    for gap in shell_gaps(len(out)):
        for i in range(gap, len(out)):
            current = out[i]
            j = i
            # Gapped insertion: shift larger elements one gap to the right.
            while j >= gap and current < out[j - gap]:
                out[j] = out[j - gap]
                j -= gap
            out[j] = current
    return out


def main() -> None:
    """Show Shell's gap sequence and a Shell sort, then the edge cases and a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.sorting.shellsort.shell_sort
    """
    print("== Shell sort ==")
    # Large gaps move far-away elements early; the final gap 1 is a plain insertion sort.
    print(f"shell_gaps(10) -> {shell_gaps(10)}")
    numbers = [23, 12, 1, 8, 34, 54, 2, 3, 9, 15]
    print(f"shell_sort({numbers}) -> {shell_sort(numbers)}")
    print(f"shell_sort([]) -> {shell_sort([])}, shell_gaps(1) -> {shell_gaps(1)}")
    try:
        shell_sort([3, "a", 1])  # type: ignore[type-var]
    except TypeError as error:
        print(f"shell_sort([3, 'a', 1]) -> error: {error}")


if __name__ == "__main__":
    main()
