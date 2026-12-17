"""Remove duplicates from a sorted array with slow/fast pointers.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def remove_duplicates(sorted_items: Sequence[int]) -> list[int]:
    """Return a NEW list with each value of sorted ``sorted_items`` kept once.

    Slow/fast pointers: ``fast`` scans every element, ``out`` (the slow side)
    grows only when ``fast`` finds a value different from the last kept one.
    Because the input is sorted, equal values are adjacent, so comparing with
    the last kept value is enough. The input is not modified.

    Complexity: O(n) time, O(n) space for the result.
    """
    out: list[int] = []
    for fast in range(len(sorted_items)):
        if not out or sorted_items[fast] != out[-1]:
            out.append(sorted_items[fast])
    return out


def main() -> None:
    """Keep one copy of each value of a sorted list with a slow and a fast pointer, then a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.twopointers.removeduplicates.remove_duplicates
    """
    print("== Remove duplicates from a sorted list ==")
    items = [1, 1, 2, 3, 3, 3, 4]
    # Duplicates are neighbours in sorted input, so comparing with the last kept value is enough.
    print(f"remove_duplicates({items}) -> {remove_duplicates(items)} (input unchanged: {items})")
    print(
        f"remove_duplicates([7, 7, 7]) -> {remove_duplicates([7, 7, 7])}, "
        f"remove_duplicates([]) -> {remove_duplicates([])}"
    )
    try:
        remove_duplicates(None)  # type: ignore[arg-type]
    except TypeError as error:
        print(f"remove_duplicates(None) -> error: {error}")


if __name__ == "__main__":
    main()
